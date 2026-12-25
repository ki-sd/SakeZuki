package com.sakezuki.backend.ugc;

import com.sakezuki.backend.config.MysqlNamedLock;
import com.sakezuki.backend.image.ImageAssetService;
import com.sakezuki.backend.image.ImagePublicationService;
import com.sakezuki.backend.image.ImageStores;
import com.sakezuki.imagecore.ImageFailure;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
class AdminSakeImages {
    record Start(String expectedVersion, String sourceUrl) {}
    record Remove(String expectedVersion, String reason) {}
    record Job(UUID id, String state, boolean expired) {}
    record Current(boolean enabled, boolean removalEnabled, String version, String imageUrl, String sourceType,
                   String sourceUrl, String rightsState, Job pending) {}
    private record Work(UUID id, long sake, Long actor, String version, String requestHash, String fileHash,
                        String approvalHash, String sourceUrl, String state, Long grant, long generation, boolean expired) {
        Job view() { return new Job(id, state, expired); }
    }
    private record CurrentLink(String version, String url, String asset, String sourceType,
                               String sourceUrl, Long grant, boolean live) {}

    private final JdbcClient sql;
    private final DataSource dataSource;
    private final AdminReviewAccess access;
    private final CatalogRegistration catalog;
    private final AdminSakeMapper mapper;
    private final ImageAssetService images;
    private final ImagePublicationService publication;
    private final ImageStores stores;
    private final ReviewImagePolicy reviewPolicy;
    private final SakeChangeHistory history;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final boolean approvalEnabled;

    AdminSakeImages(JdbcClient sql, DataSource dataSource, AdminReviewAccess access, CatalogRegistration catalog,
                    AdminSakeMapper mapper, ImageAssetService images, ImagePublicationService publication,
                    ImageStores stores, ReviewImagePolicy reviewPolicy, SakeChangeHistory history, ObjectMapper json,
                    PlatformTransactionManager manager, @Value("${ugc.image-approval.enabled:false}") boolean approvalEnabled) {
        this.sql = sql;
        this.dataSource = dataSource;
        this.access = access;
        this.catalog = catalog;
        this.mapper = mapper;
        this.images = images;
        this.publication = publication;
        this.stores = stores;
        this.reviewPolicy = reviewPolicy;
        this.history = history;
        this.json = json;
        this.approvalEnabled = approvalEnabled;
        this.tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @org.springframework.transaction.annotation.Transactional(readOnly=true,
            isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Current current(long actor, long sake) {
        access.requireCurrent(actor);
        var link = currentLink(sake);
        var pending = sql.sql("""
                SELECT id,state,expires_at<=UTC_TIMESTAMP(6) expired FROM SAKE_IMAGE_CHANGE_JOB
                WHERE sake_no=? AND actor_no=? AND state IN ('UPLOAD','REVIEW','APPROVED')
                  AND expires_at>UTC_TIMESTAMP(6)
                ORDER BY created_at DESC,id DESC LIMIT 1
                """).params(sake, actor).query((rs, n) ->
                        new Job(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getBoolean(3))).optional().orElse(null);
        String rights = link.grant() == null ? null : link.live() ? "PUBLIC_WEB" : "NOT_PUBLIC";
        return new Current(available(), reviewPolicy.enabled(), link.version(), link.url(), link.sourceType(), link.sourceUrl(), rights, pending);
    }

    Job start(long actor, long sake, UUID key, Start request) throws IOException {
        String source = source(request.sourceUrl());
        String hash = digest("START", sake, request.expectedVersion(), source);
        return serialized(key, () -> tx.execute(status -> {
            access.lockCurrent(actor);
            requireAvailable();
            var previous = byKey(key);
            if (previous != null) return replay(previous, actor, sake, hash);
            lockCatalog(sake);
            requireVersion(sake, request.expectedVersion());
            if (sql.sql("""
                    SELECT COUNT(*) FROM SAKE_IMAGE_CHANGE_JOB WHERE actor_no=?
                      AND created_at>UTC_TIMESTAMP(6)-INTERVAL 1 MINUTE
                    """).param(actor).query(Integer.class).single() >= 8)
                throw SubmissionErrors.error(429, "이미지 작업 요청이 많습니다.");
            UUID id = UUID.randomUUID();
            insert(id, key, sake, actor, request.expectedVersion(), hash, source, "UPLOAD");
            return new Job(id, "UPLOAD", false);
        }));
    }

    Job upload(long actor, UUID id, String filename, String mime, byte[] bytes) throws IOException {
        validateFile(filename, mime, bytes);
        String hash = digest(mime, ImageTransform.sha256(bytes));
        return serialized(id, () -> {
            var work = tx.execute(status -> {
                access.lockCurrent(actor);
                requireAvailable();
                var row = owned(id, actor);
                if (row.expired() || !java.util.Set.of("UPLOAD","REVIEW","APPROVED","PUBLISHED").contains(row.state())
                        || (row.fileHash() != null && !row.fileHash().equals(hash))) throw conflict();
                if ("UPLOAD".equals(row.state())) {
                    lockCatalog(row.sake());
                    requireVersion(row.sake(), row.version());
                    sql.sql("UPDATE SAKE_IMAGE_CHANGE_JOB SET file_hash=? WHERE id=?").params(hash,id.toString()).update();
                }
                return row;
            });
            if (!"UPLOAD".equals(work.state())) return work.view();
            try {
                try (var permit = images.admit()) {
                    var output = ImageTransform.convertCatalog(mime, bytes, new ImageTransform.Edit(0,null));
                    permit.stageCatalog(id,id,"sake-image-job:" + id,output,() -> {
                        access.lockCurrent(actor);
                        requireAvailable();
                        if (owned(id,actor).expired()) throw conflict();
                    });
                }
            } catch (ImageFailure failure) {
                if (failure.category() == ImageFailure.Category.INVALID_IMAGE)
                    throw SubmissionErrors.error(422, "JPEG 또는 PNG 이미지 내용을 확인해 주세요.");
                throw unavailable();
            } catch (IOException failure) {
                throw unavailable();
            }
            return tx.execute(status -> {
                access.lockCurrent(actor);
                requireAvailable();
                var row = owned(id, actor);
                if (row.expired() || !"UPLOAD".equals(row.state())) throw conflict();
                transition(row, "REVIEW");
                return new Job(id, "REVIEW", false);
            });
        });
    }

    ImageAssetService.StagedImage preview(long actor, long sake, UUID id) throws IOException {
        return serialized(id, () -> {
            access.requireCurrent(actor);
            requireAvailable();
            var row = owned(id, actor);
            if (row.sake() != sake || row.expired() || !java.util.Set.of("REVIEW","APPROVED").contains(row.state()))
                throw conflict();
            return images.readSubmissionStaging(id);
        });
    }

    Job approve(long actor, long sake, UUID id, ImageApprovalService.Rights rights) throws IOException {
        if (rights != null) {
            if (!"GRANTED".equals(rights.decision()) || !"PUBLIC_WEB".equals(rights.scope())) throw invalid("rights");
            SubmissionInput.text(rights.evidence(), 500, true, "rights.evidence");
        }
        var from = rights == null ? null : instant(rights.validFrom());
        var until = rights == null || rights.validUntil() == null ? null : instant(rights.validUntil());
        if (until != null && !until.isAfter(from)) throw invalid("rights.validUntil");
        String hash = digest(rights);
        return serialized(id, () -> {
            var approved = tx.execute(status -> {
                access.lockCurrent(actor);
                requireAvailable();
                var row = owned(id, actor);
                if (row.sake() != sake || (rights != null && row.approvalHash() != null && !row.approvalHash().equals(hash))) throw conflict();
                if ("PUBLISHED".equals(row.state())) return row;
                if (row.expired() || !java.util.Set.of("REVIEW","APPROVED").contains(row.state())) throw conflict();
                lockCatalog(sake);
                requireVersion(sake, row.version());
                requireNotStopped(id, sake);
                publication.lockVerifiedSubmissionStaging(id);
                if ("REVIEW".equals(row.state())) {
                    if (rights == null) throw conflict();
                    Instant now = sql.sql("SELECT UTC_TIMESTAMP(6)").query(LocalDateTime.class).single().toInstant(ZoneOffset.UTC);
                    if (from.isAfter(now) || (until != null && !until.isAfter(now))) throw invalid("rights.validity");
                    long grant = publication.recordRights(id, ImagePublicationService.Decision.GRANTED,
                            rights.evidence(), "member:" + actor, from, until);
                    sql.sql("""
                            UPDATE SAKE_IMAGE_CHANGE_JOB SET grant_id=?,approval_hash=?,state='APPROVED',
                                generation=generation+1 WHERE id=?
                            """).params(grant,hash,id.toString()).update();
                    return find(id);
                }
                return row;
            });
            if ("PUBLISHED".equals(approved.state())) return approved.view();

            // 전송 구간에는 작업 단위 세션 락만 유지한다. 발행 트랜잭션이 링크와 이력을 함께 확정한다.
            var staging = tx.execute(status -> publication.lockVerifiedSubmissionStaging(id));
            var promotion = new ImageAssetService.Promotion(approved.grant(), staging, () -> {
                access.lockCurrent(actor);
                requireAvailable();
                requireGeneration(approved);
            }, ignored -> {});
            try (var permit = images.admit()) {
                var delivery = permit.promote(id, promotion);
                return tx.execute(status -> {
                    access.lockCurrent(actor);
                    requireAvailable();
                    var row = requireGeneration(approved);
                    lockCatalog(sake);
                    var before = currentLink(sake);
                    if (!before.version().equals(row.version())) throw conflict();
                    requireNotStopped(id, sake);
                    images.requirePrepared(id, promotion, delivery);
                    publication.publishPrimary(sake, id, row.grant(), delivery);
                    recordImage(sake,actor,before,id.toString(),row.grant(),row.sourceUrl(),null);
                    transition(row,"PUBLISHED");
                    return new Job(id,"PUBLISHED",false);
                });
            } catch (ImageAssetService.PromotionRejected | ImageAssetService.QuarantinedImageException failure) {
                throw conflict();
            }
        });
    }

    void cancel(long actor, long sake, UUID id) throws IOException {
        serialized(id, () -> tx.execute(status -> {
            access.lockCurrent(actor);
            var row = owned(id,actor);
            if (row.sake() != sake || !java.util.Set.of("UPLOAD","REVIEW","APPROVED","EXPIRED","CLEANED").contains(row.state()))
                throw conflict();
            if (!row.expired()) sql.sql("""
                    UPDATE SAKE_IMAGE_CHANGE_JOB SET expires_at=UTC_TIMESTAMP(6),state='EXPIRED',generation=generation+1
                    WHERE id=?
                    """).param(id.toString()).update();
            return null;
        }));
    }

    Job remove(long actor, long sake, UUID key, Remove request) throws IOException {
        SubmissionInput.text(request.reason(),500,true,"reason");
        String hash = digest("REMOVE", sake, request);
        return serialized(key, () -> tx.execute(status -> {
            access.lockCurrent(actor);
            reviewPolicy.require();
            var previous = byKey(key);
            if (previous != null) return replay(previous, actor, sake, hash);
            lockCatalog(sake);
            var before = currentLink(sake);
            if (!before.version().equals(request.expectedVersion())) throw conflict();
            if (before.asset() == null && before.url() == null) return new Job(key,"REMOVED",false);
            sql.sql("UPDATE SAKE_IMAGE SET withdrawn_at=UTC_TIMESTAMP(6) WHERE active_primary_sake=?")
                    .param(sake).update();
            // 제거 표식이 가이드 사설 이미지나 레거시 URL의 재등장을 막는다.
            UUID id = UUID.randomUUID();
            insert(id,key,sake,actor,request.expectedVersion(),hash,null,"REMOVED");
            recordImage(sake,actor,before,null,null,null,request.reason());
            return new Job(id,"REMOVED",false);
        }));
    }

    private CurrentLink currentLink(long sake) {
        var product = mapper.detail(sake);
        if (product == null) throw SubmissionErrors.error(404,"상품을 찾을 수 없습니다.");
        return sql.sql("""
                SELECT a.id, a.source_type, p.rights_event_id,
                    EXISTS(SELECT 1 FROM PUBLIC_SAKE_IMAGE i WHERE i.link_id=p.id),
                    SHA2(JSON_ARRAY(s.image_url,p.id,p.rights_event_id,
                        (SELECT j.asset_id FROM CATALOG_IMAGE_JOB j WHERE j.active_sake=s.no AND j.state='SUCCEEDED' LIMIT 1),
                        (SELECT id FROM SAKE_IMAGE_CHANGE_JOB j WHERE j.sake_no=s.no AND j.state IN ('PUBLISHED','REMOVED')
                         ORDER BY j.created_at DESC,j.id DESC LIMIT 1)),256),
                    j.source_url
                FROM SAKE s LEFT JOIN SAKE_IMAGE p ON p.active_primary_sake=s.no
                LEFT JOIN IMAGE_ASSET a ON a.id=p.asset_id
                LEFT JOIN SAKE_IMAGE_CHANGE_JOB j ON j.id=a.id AND j.state='PUBLISHED'
                WHERE s.no=?
                """).param(sake).query((rs,n) -> new CurrentLink(rs.getString(5),product.imageUrl(),rs.getString(1),
                        rs.getString(2),rs.getString(6),rs.getObject(3,Long.class),rs.getBoolean(4))).optional()
                .orElseThrow(() -> SubmissionErrors.error(404,"상품을 찾을 수 없습니다."));
    }

    private void recordImage(long sake, long actor, CurrentLink before, String after, Long grant, String source, String reason) {
        Map<String,SakeChangeHistory.Change> changes = new LinkedHashMap<>();
        String prior = before.asset() != null ? before.asset() : before.url() != null ? "기존 상품 이미지" : null;
        changes.put("primaryImage",new SakeChangeHistory.Change(prior,after));
        if (before.grant() != null || grant != null)
            changes.put("imageRights",new SakeChangeHistory.Change(before.grant(),grant));
        String priorHost = before.sourceUrl() == null ? null : URI.create(before.sourceUrl()).getHost();
        String newHost = source == null ? null : URI.create(source).getHost();
        if (!java.util.Objects.equals(priorHost,newHost))
            changes.put("imageSource",new SakeChangeHistory.Change(priorHost,newHost));
        if (reason != null) changes.put("imageReason",new SakeChangeHistory.Change(null,reason));
        history.append(sake,actor,SakeChangeHistory.Origin.ADMIN_IMAGE,null,changes);
    }

    private void lockCatalog(long sake) {
        catalog.lockWrites();
        sql.sql("SELECT no FROM SAKE WHERE no=? FOR UPDATE").param(sake).query(Long.class).optional()
                .orElseThrow(() -> SubmissionErrors.error(404,"상품을 찾을 수 없습니다."));
    }

    private void requireVersion(long sake, String version) {
        if (!currentLink(sake).version().equals(version)) throw conflict();
    }

    private void requireNotStopped(UUID id, long sake) {
        if (Boolean.TRUE.equals(sql.sql("""
                SELECT EXISTS(SELECT 1 FROM UGC_IMAGE_STOP WHERE root_or_asset=? AND sake_no IN (0,?))
                """).params(id.toString(),sake).query(Boolean.class).single())) throw conflict();
    }

    private Work find(UUID id) {
        return sql.sql("""
                SELECT sake_no,actor_no,expected_version,request_hash,file_hash,approval_hash,source_url,
                    state,grant_id,generation,expires_at<=UTC_TIMESTAMP(6)
                FROM SAKE_IMAGE_CHANGE_JOB WHERE id=?
                """).param(id.toString()).query((rs,n) -> new Work(id,rs.getLong(1),rs.getObject(2,Long.class),
                        rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),
                        rs.getString(8),rs.getObject(9,Long.class),rs.getLong(10),rs.getBoolean(11))).optional().orElse(null);
    }

    private Work owned(UUID id, long actor) {
        var row = find(id);
        if (row == null || row.actor() == null || row.actor() != actor)
            throw SubmissionErrors.error(404,"이미지 작업을 찾을 수 없습니다.");
        return row;
    }

    private Work requireGeneration(Work previous) {
        var row = owned(previous.id(), previous.actor());
        if (row.expired() || row.generation() != previous.generation() || !"APPROVED".equals(row.state())) throw conflict();
        return row;
    }

    private Job replay(Work previous, long actor, long sake, String hash) {
        if (previous.actor() == null || previous.actor() != actor || previous.sake() != sake
                || !previous.requestHash().equals(hash)) throw conflict();
        return previous.view();
    }

    private Work byKey(UUID key) {
        return sql.sql("SELECT id FROM SAKE_IMAGE_CHANGE_JOB WHERE request_key=?").param(key.toString())
                .query(String.class).optional().map(UUID::fromString).map(this::find).orElse(null);
    }

    private void insert(UUID id, UUID key, long sake, long actor, String version, String hash, String source, String state) {
        sql.sql("""
                INSERT INTO SAKE_IMAGE_CHANGE_JOB(id,request_key,sake_no,actor_no,expected_version,request_hash,source_url,state,expires_at)
                VALUES (?,?,?,?,?,?,?,?,UTC_TIMESTAMP(6)+INTERVAL 1 DAY)
                """).params(id.toString(),key.toString(),sake,actor,version,hash,source,state).update();
    }

    private void transition(Work row, String next) {
        if (sql.sql("UPDATE SAKE_IMAGE_CHANGE_JOB SET state=?,generation=generation+1 WHERE id=? AND generation=?")
                .params(next,row.id().toString(),row.generation()).update() != 1) throw conflict();
    }

    boolean available() {
        return approvalEnabled && reviewPolicy.enabled() && stores.storage(ImageStores.Area.STAGING).isPresent()
                && stores.storage(ImageStores.Area.DELIVERY).isPresent()
                && stores.canErase(ImageStores.Area.STAGING) && stores.canErase(ImageStores.Area.DELIVERY);
    }

    private void requireAvailable() {
        if (!available()) throw unavailable();
    }

    @Scheduled(scheduler="imageApprovalScheduler",fixedDelay=60000,initialDelay=60000)
    void reap() {
        if (!stores.canErase(ImageStores.Area.STAGING) || !stores.canErase(ImageStores.Area.DELIVERY)) return;
        var jobs = sql.sql("""
                SELECT id FROM SAKE_IMAGE_CHANGE_JOB WHERE state IN ('UPLOAD','REVIEW','APPROVED','EXPIRED')
                    AND expires_at<=UTC_TIMESTAMP(6) ORDER BY expires_at,id LIMIT 8
                """).query(String.class).list();
        for (String job : jobs) {
            UUID id = UUID.fromString(job);
            try {
                serialized(id, () -> { erase(id); return null; });
            } catch (IOException | RuntimeException failure) {
                org.slf4j.LoggerFactory.getLogger(AdminSakeImages.class)
                        .warn("Catalog image expiry deferred ({})",failure.getClass().getSimpleName());
            }
        }
    }

    private record ObjectToErase(long id, ImageStores.Area area, String key) {}

    private void erase(UUID id) throws IOException {
        var targets = tx.execute(status -> {
            var row = find(id);
            if (row == null || !row.expired() || !java.util.Set.of("UPLOAD","REVIEW","APPROVED","EXPIRED").contains(row.state()))
                return null;
            String asset = id.toString();
            var evidence = sql.sql("SELECT evidence_ref FROM IMAGE_ASSET WHERE id=? FOR UPDATE").param(asset)
                    .query(String.class).optional();
            boolean present = evidence.isPresent();
            if (present && !evidence.get().equals("sake-image-job:" + id)) return null;
            if (present && Boolean.TRUE.equals(sql.sql("""
                    SELECT EXISTS(SELECT 1 FROM SAKE_IMAGE WHERE asset_id=?)
                        OR EXISTS(SELECT 1 FROM SUBMISSION_ATTACHMENT WHERE asset_id=?)
                        OR EXISTS(SELECT 1 FROM SUBMISSION_IMAGE_EDIT WHERE id=? OR root_id=?)
                        OR EXISTS(SELECT 1 FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE asset_id=?)
                        OR EXISTS(SELECT 1 FROM CATALOG_IMAGE_JOB WHERE asset_id=?)
                    """).params(asset,asset,asset,asset,asset,asset).query(Boolean.class).single())) return null;
            if (present) sql.sql("UPDATE IMAGE_ASSET SET erasure_sealed=TRUE WHERE id=?").param(asset).update();
            if (!"EXPIRED".equals(row.state())) transition(row,"EXPIRED");
            return sql.sql("""
                    SELECT o.id,o.storage_area,o.object_key FROM IMAGE_OBJECT o JOIN IMAGE_ASSET a ON a.id=o.asset_id
                    WHERE o.asset_id=? AND o.storage_area IN ('STAGING','DELIVERY')
                      AND o.object_key=CONCAT('asset/',a.id,'/',a.transform_version,'/',a.transformed_sha256,
                        IF(a.transformed_mime='image/png','.png','.jpg'))
                    """).param(asset).query((rs,n) -> new ObjectToErase(rs.getLong(1), ImageStores.Area.valueOf(rs.getString(2)),
                            rs.getString(3))).list();
        });
        if (targets == null) return;
        for (var target : targets) stores.erase(target.area(),new ImageStorage.ObjectKey(target.key()));
        tx.executeWithoutResult(status -> {
            for (var target : targets) sql.sql("DELETE FROM IMAGE_OBJECT WHERE id=? AND asset_id=?")
                    .params(target.id(),id.toString()).update();
            // 권리 원장의 승인 증빙은 유지한다. 객체와 라이선스가 없는 임시 자산만 지운다.
            sql.sql("""
                    DELETE FROM IMAGE_ASSET WHERE id=? AND NOT EXISTS(
                        SELECT 1 FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?)
                        AND NOT EXISTS(SELECT 1 FROM IMAGE_OBJECT WHERE asset_id=?)
                    """).params(id.toString(),id.toString(),id.toString()).update();
            transition(find(id),"CLEANED");
        });
    }

    private <T> T serialized(UUID id, IoWork<T> work) throws IOException {
        try (var lock = new MysqlNamedLock(dataSource,"sake-image:" + id,0)) {
            if (!lock.acquired()) throw conflict();
            return work.run();
        } catch (SQLException failure) {
            throw unavailable();
        }
    }

    @FunctionalInterface private interface IoWork<T> { T run() throws IOException; }

    private String digest(Object... values) {
        return ImageTransform.sha256(json.writeValueAsString(values).getBytes(StandardCharsets.UTF_8));
    }

    private static void validateFile(String name, String mime, byte[] bytes) {
        if (bytes.length > SubmissionLimits.FILE_BYTES) throw SubmissionErrors.error(413,"이미지 용량을 줄여 주세요.");
        String lower = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        boolean jpeg = "image/jpeg".equals(mime) && (lower.endsWith(".jpg") || lower.endsWith(".jpeg"));
        boolean png = "image/png".equals(mime) && lower.endsWith(".png");
        if (!jpeg && !png) throw invalid("file");
    }

    private static String source(String value) {
        SubmissionInput.text(value,1000,true,"sourceUrl");
        try {
            URI uri = URI.create(value);
            if (uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && uri.getPort() <= 65535) return value;
        } catch (IllegalArgumentException ignored) {}
        throw invalid("sourceUrl");
    }

    private static Instant instant(String text) {
        try { return Instant.parse(text); }
        catch (java.time.DateTimeException | NullPointerException failure) { throw invalid("rights.validity"); }
    }

    private static org.springframework.web.server.ResponseStatusException invalid(String field) {
        return SubmissionInput.invalid(field);
    }

    private static org.springframework.web.server.ResponseStatusException conflict() {
        return SubmissionErrors.error(409,"이미지나 작업 상태가 변경되었습니다. 현재 상태를 확인해 주세요.");
    }

    private static org.springframework.web.server.ResponseStatusException unavailable() {
        return SubmissionErrors.error(503,"이미지 검수 또는 저장소를 사용할 수 없습니다.");
    }
}
