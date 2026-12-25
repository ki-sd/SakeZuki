package com.sakezuki.backend.ugc;

import com.sakezuki.backend.image.ImageAssetService;
import com.sakezuki.backend.image.ImagePublicationService;
import com.sakezuki.imagecore.ImageFailure;
import com.sakezuki.imagecore.ImageTransform;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
class ReviewImages {
    private final AdminReviewAccess access;
    private final AdminReviewRepository reviews;
    private final SubmissionRepository submissions;
    private final ImageApprovalJobs jobs;
    private final ReviewImageState state;
    private final ReviewImagePolicy policy;
    private final ImageAssetService images;
    private final ImagePublicationService publication;
    private final CatalogRegistration catalog;
    private final SakeChangeHistory sakeHistory;
    private final JdbcClient sql;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    ReviewImages(AdminReviewAccess access, AdminReviewRepository reviews, SubmissionRepository submissions,
                 ImageApprovalJobs jobs, ReviewImageState state, ReviewImagePolicy policy, ImageAssetService images,
                 ImagePublicationService publication, CatalogRegistration catalog, JdbcClient sql, ObjectMapper json,
                 PlatformTransactionManager manager, SakeChangeHistory sakeHistory) {
        this.access=access;
        this.reviews=reviews;
        this.submissions=submissions;
        this.jobs=jobs;
        this.state=state;
        this.policy=policy;
        this.images=images;
        this.publication=publication;
        this.catalog=catalog;
        this.sakeHistory=sakeHistory;
        this.sql=sql;
        this.json=json;
        tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    record EditRequest(Long expectedVersion, UUID sourceAsset, Integer rotation, ImageTransform.Crop crop, String reason) {}
    record Choice(Long expectedVersion, String mode, UUID asset, String reason) {}
    record Consent(Long expectedVersion, String policyVersion, String material, UUID sourceAsset, Boolean accepted) {}
    record Stop(UUID asset, Long sakeNo, String reason) {}
    record Preview(UUID asset, String sha256, String transformVersion) {}
    record LicenseStatus(ReviewImageState.License information, ReviewImageState.License image,
                         ReviewImageState.License imageEdit) {}
    record Current(int revision, long version, UUID userAttachment, UUID selectedAsset, boolean enabled,
                   String policyVersion, boolean independentSelection, boolean editableSelection, LicenseStatus licenses,
                   RightsTarget pendingRightsTarget) {}
    record OwnerLicenses(int revision, long version, UUID sourceAsset, boolean writable, LicenseStatus licenses) {}
    record RightsTarget(Long sakeNo, UUID asset, UUID root, boolean publiclyAvailable, boolean rootStopped) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Current current(long actor, UUID id) {
        access.requireCurrent(actor);
        var head = reviews.find(id,false).orElseThrow(SubmissionErrors::missing);
        UUID attachment=attachment(head);
        UUID selected=state.selected(head.id(),head.revision()).orElse(null);
        var selection=selected==null ? null : state.byId(selected).orElse(null);
        boolean independent=selection!=null && state.byId(selection.root()).filter(root -> root.source()==null).isPresent();
        return new Current(head.revision(),head.version(),attachment,selected,policy.enabled(),policy.version(),independent,
                selection!=null && selection.source()==null,licenses(head,attachment),pendingRightsTarget(head));
    }

    private RightsTarget pendingRightsTarget(AdminReviewRepository.Head head) {
        if (!policy.enabled() || !"PENDING".equals(head.status())) return null;
        return jobs.latest(head.id(),false).filter(job -> job.revision()==head.revision() && job.due()!=null)
                .map(job -> {
                    UUID root=state.root(job.asset());
                    return new RightsTarget(null,job.asset(),root,false,state.explicitlyStopped(root));
                }).orElse(null);
    }

    ReviewImagePolicy.Presentation presentation() { return policy.presentation(); }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public OwnerLicenses ownerLicenses(long owner, UUID id) {
        var head=reviews.find(id,false).filter(row -> row.owner()==owner).orElseThrow(SubmissionErrors::missing);
        UUID attachment=attachment(head);
        boolean writable=policy.consentTerms()!=null && "PENDING".equals(head.status()) && !jobs.hasActive(head.id());
        return new OwnerLicenses(head.revision(),head.version(),attachment,writable,licenses(head,attachment));
    }

    private UUID attachment(AdminReviewRepository.Head head) {
        String id=reviews.current(head).attachmentId();
        return id==null ? null : UUID.fromString(id);
    }

    private LicenseStatus licenses(AdminReviewRepository.Head head, UUID attachment) {
        if (!policy.enabled()) return new LicenseStatus(null,null,null);
        var info=state.informationLicense(head,policy.version()).orElse(null);
        if (attachment==null || state.stopped(attachment)) return new LicenseStatus(info,null,null);
        int scope=ReviewImageState.PUBLIC_SCOPE;
        return new LicenseStatus(info,state.imageLicense(head,attachment,policy.version(),scope).orElse(null),
                state.imageLicense(head,attachment,policy.version(),scope | ReviewImageState.EDIT).orElse(null));
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public java.util.List<RightsTarget> rightsTargets(long actor, long sakeNo) {
        access.requireCurrent(actor);
        policy.require();
        if (sakeNo<1) throw SubmissionInput.invalid("sakeNo");
        // 상품 링크에서 조회하므로 탈퇴로 제보가 삭제되어도 공개 자산을 찾을 수 있다.
        return sql.sql("""
                SELECT links.asset_id,COALESCE(a.ugc_root_asset_id,a.id),
                    EXISTS (SELECT 1 FROM PUBLIC_SAKE_IMAGE p WHERE p.sake_no=? AND p.asset_id=a.id),
                    EXISTS (SELECT 1 FROM UGC_IMAGE_STOP stop WHERE stop.sake_no=0
                        AND stop.root_or_asset=COALESCE(a.ugc_root_asset_id,a.id))
                FROM (SELECT asset_id,MAX(id) latest FROM SAKE_IMAGE WHERE sake_no=? GROUP BY asset_id) links
                JOIN IMAGE_ASSET a ON a.id=links.asset_id
                ORDER BY links.latest DESC LIMIT 50
                """).params(sakeNo,sakeNo).query((rs,row) -> new RightsTarget(sakeNo,UUID.fromString(rs.getString(1)),
                UUID.fromString(rs.getString(2)),rs.getBoolean(3),rs.getBoolean(4))).list();
    }

    Preview stage(long actor, UUID id, UUID key, EditRequest request, String mime, byte[] upload) {
        policy.require();
        if ((upload==null)==(request.sourceAsset()==null)) throw SubmissionInput.invalid("sourceAsset");
        if (upload!=null && upload.length>ImageTransform.CATALOG_INPUT_BYTES)
            throw SubmissionErrors.error(413,"이미지 용량을 줄여 주세요.");
        if (upload!=null && !ImageTransform.JPEG.equals(mime) && !ImageTransform.PNG.equals(mime))
            throw SubmissionErrors.error(415,"JPEG 또는 PNG만 업로드할 수 있습니다.");
        SubmissionInput.text(request.reason(),500,true,"reason");
        ImageTransform.Edit settings;
        try { settings=new ImageTransform.Edit(request.rotation()==null ? 0 : request.rotation(),request.crop()); }
        catch (IllegalArgumentException invalid) { throw SubmissionInput.invalid("rotation"); }
        try (var permit=images.admit()) {
            var edit=tx.execute(status -> claim(actor,id,key,request,settings,mime,upload));
            if (edit==null) throw SubmissionErrors.conflict();
            if (edit.ready()) return receipt(edit.id());
            try {
                var input=edit.source()==null ? null : images.readSubmissionStaging(edit.source());
                var output=ImageTransform.convertCatalog(input==null ? mime : input.media().mimeType(),
                        input==null ? upload : input.bytes(),settings);
                if (!edit.hash().equals(output.original().sha256())) throw SubmissionErrors.conflict();
                // 저장 의도와 세대를 확인한 뒤 DB 트랜잭션 밖에서 STAGING에 쓴다.
                permit.stageCatalog(edit.id(),edit.root(),output,() -> fence(actor,id,request.expectedVersion(),edit));
                tx.executeWithoutResult(status -> {
                    fence(actor,id,request.expectedVersion(),edit);
                    state.ready(edit);
                });
                return receipt(edit.id());
            } catch (IOException | ImageFailure | RuntimeException failure) {
                try { tx.executeWithoutResult(status -> state.release(edit)); }
                catch (RuntimeException cleanupFailure) { failure.addSuppressed(cleanupFailure); }
                throw failure;
            }
        } catch (ImageFailure invalid) {
            if (invalid.category()==ImageFailure.Category.INVALID_IMAGE)
                throw SubmissionErrors.error(422,"이미지 또는 편집 범위를 확인해 주세요. ("+invalid.getMessage()+")");
            throw unavailable();
        } catch (ImageAssetService.PromotionRejected conflict) {
            throw SubmissionErrors.conflict();
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private ReviewImageState.Edit claim(long actor, UUID id, UUID key, EditRequest request, ImageTransform.Edit edit,
                                        String mime, byte[] upload) {
        var head=locked(actor,id,request.expectedVersion());
        var previous=state.byKey(actor,key);
        if (previous.isPresent() && !previous.get().submission().equals(head.id())) throw SubmissionErrors.conflict();
        UUID source=request.sourceAsset();
        UUID created=UUID.randomUUID();
        UUID root=source==null ? created : state.root(source);
        verifySource(head,source,root);
        var input=source==null ? new ReviewImageState.VerifiedInput(mime,ImageTransform.sha256(upload))
                : state.verifiedInput(source).orElseThrow(SubmissionErrors::conflict);
        String spec=json.writeValueAsString(edit);
        String fingerprint=ImageTransform.sha256(("image-v3\n"+input.mime()+"\n"+input.hash()+"\n"+spec)
                .getBytes(StandardCharsets.UTF_8));
        String requestHash=ImageTransform.sha256(("review-edit-v1\n"+head.id()+"\n"+head.version()+"\n"+source
                +"\n"+fingerprint+"\n"+request.reason()).getBytes(StandardCharsets.UTF_8));
        if (previous.isPresent() && !previous.get().hash().equals(requestHash)) throw SubmissionErrors.conflict();
        var existing=previous.isPresent() ? state.byId(previous.get().editId())
                : state.byFingerprint(head.id(),source,fingerprint);
        if (existing.isEmpty()) {
            state.insert(created,head,actor,fingerprint,source,root,input.hash(),spec,request.reason());
            state.bindRequest(actor,key,requestHash,head.id(),created);
            return state.byId(created).orElseThrow();
        }
        var saved=existing.get();
        verifySource(head,saved.source(),saved.root());
        if (previous.isEmpty()) state.bindRequest(actor,key,requestHash,head.id(),saved.id());
        if (saved.ready()) return saved;
        // 다른 세대가 처리 중이어도 이 키의 연결은 커밋한 뒤 호출자에게 경합을 알린다.
        if (saved.leased()) return null;
        state.reclaim(saved);
        return state.byId(saved.id()).orElseThrow();
    }

    private void fence(long actor, UUID id, Long version, ReviewImageState.Edit edit) {
        var head=locked(actor,id,version);
        verifySource(head,edit.source(),edit.root());
        if (state.byId(edit.id()).filter(current -> current.leased() && !current.ready()
                && current.generation()==edit.generation()).isEmpty()) throw SubmissionErrors.conflict();
    }

    private void verifySource(AdminReviewRepository.Head head, UUID source, UUID root) {
        // 회원 → 제보 → 원천 자산 순으로 잠가 정리·권리 철회와 선택을 직렬화한다.
        state.lockRoot(root);
        if (state.stopped(root)) throw SubmissionErrors.conflict();
        if (source==null) return;
        boolean user=source.toString().equals(reviews.current(head).attachmentId());
        boolean replacement=state.selected(head.id(),head.revision()).filter(source::equals).isPresent()
                && state.byId(source).filter(e -> e.source()==null).isPresent();
        if (!user && !replacement) throw SubmissionErrors.missing();
        if (user) requireEditLicense(head,root);
    }

    private void requireEditLicense(AdminReviewRepository.Head head, UUID root) {
        requireImageLicense(head,root,policy.version(),true);
    }

    record ApprovedRights(Instant expiresAt, ReviewImageState.License license) {}

    ApprovedRights validateApproval(AdminReviewRepository.Head head, UUID asset, boolean selected,
                                    String materialPolicy, Instant requestedUntil) {
        if (selected) {
            var edit=state.byId(asset).filter(e -> e.submission().equals(head.id()) && e.ready())
                    .orElseThrow(SubmissionErrors::conflict);
            state.lockRoot(edit.root());
            if (state.stopped(edit.root())) throw SubmissionErrors.conflict();
            // 독립 교체 원천은 사용자 첨부의 동의를 상속하지 않는다.
            if (edit.source()==null || state.byId(edit.root()).filter(e -> e.source()==null && e.submission().equals(head.id())).isPresent())
                return new ApprovedRights(requestedUntil,null);
            return boundGrant(requireImageLicense(head,edit.root(),materialPolicy,true),requestedUntil);
        }
        state.lockRoot(asset);
        if (state.explicitlyStopped(asset)) throw SubmissionErrors.conflict();
        return materialPolicy==null ? new ApprovedRights(requestedUntil,null)
                : boundGrant(requireImageLicense(head,asset,materialPolicy,false),requestedUntil);
    }

    private ReviewImageState.License requireImageLicense(AdminReviewRepository.Head head, UUID root, String version, boolean edited) {
        int scope=ReviewImageState.PUBLIC_SCOPE | (edited ? ReviewImageState.EDIT : 0);
        return state.imageLicense(head,root,version,scope).orElseThrow(() -> new SubmissionErrors.LicenseRequired("IMAGE"));
    }

    private static ApprovedRights boundGrant(ReviewImageState.License license, Instant requestedUntil) {
        var expiry=license.expiresAt()==null ? null : license.expiresAt().toInstant(ZoneOffset.UTC);
        if (expiry==null) return new ApprovedRights(requestedUntil,license);
        if (requestedUntil!=null && requestedUntil.isAfter(expiry)) throw SubmissionInput.invalid("rights.validUntil");
        return new ApprovedRights(requestedUntil==null ? expiry : requestedUntil,license);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AdminReviewService.Receipt select(long actor, UUID id, Choice choice) {
        policy.require();
        SubmissionInput.text(choice.reason(),500,true,"reason");
        var head=locked(actor,id,choice.expectedVersion());
        var current=reviews.current(head);
        var data=json.readValue(current.payload(),SubmissionInput.class);
        UUID selected=null;
        if ("SELECT".equals(choice.mode()) && choice.asset()!=null) {
            var edit=state.byId(choice.asset()).filter(e -> e.ready() && e.submission().equals(head.id()))
                    .orElseThrow(SubmissionErrors::missing);
            verifySource(head,edit.source(),edit.root());
            state.verifiedHash(edit.id()).orElseThrow(SubmissionErrors::conflict);
            selected=edit.id();
        } else if ("EXCLUDE".equals(choice.mode()) && choice.asset()==null) {
            data=data.withoutImage();
        } else if (!"KEEP".equals(choice.mode()) || choice.asset()!=null || current.attachmentId()==null) {
            throw SubmissionInput.invalid("mode/asset");
        }
        int next=head.revision()+1;
        submissions.revision(actor,"ADMIN",head.id(),next,head.revision(),"ADMIN_REVISION",json.writeValueAsString(data),data.attachmentId());
        if (selected!=null) state.select(head.id(),next,selected);
        reviews.advance(head,next,"PENDING");
        submissions.event(head.id(),next,actor,"ADMIN","PENDING","PENDING",choice.reason());
        return new AdminReviewService.Receipt(head.id(),"PENDING",head.version()+1,next);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ReviewImageState.License accept(long owner, UUID id, Consent consent) {
        policy.requireConsent(consent.policyVersion(),consent.accepted());
        submissions.lockActiveMember(owner);
        var head=reviews.find(id,true).filter(h -> h.owner()==owner).orElseThrow(SubmissionErrors::missing);
        verifyHead(head,consent.expectedVersion());
        jobs.requireInactive(head.id());
        boolean image="IMAGE".equals(consent.material());
        if (image) {
            if (consent.sourceAsset()==null || !consent.sourceAsset().toString().equals(reviews.current(head).attachmentId()))
                throw SubmissionErrors.missing();
            state.lockRoot(consent.sourceAsset());
            if (state.stopped(consent.sourceAsset())) throw SubmissionErrors.conflict();
        } else if (!"INFORMATION".equals(consent.material()) || consent.sourceAsset()!=null) {
            throw SubmissionInput.invalid("material/sourceAsset");
        }
        return state.accept(head.id(),head.revision(),consent.material(),consent.sourceAsset(),policy.version(),ReviewImageState.COMMON_SCOPE | (image ? ReviewImageState.EDIT : ReviewImageState.CORRECT),
                policy.validDays());
    }

    ImageAssetService.StagedImage preview(long actor, UUID id, UUID asset) throws IOException {
        policy.require();
        var before=authorizePreview(actor,id,asset);
        try {
            var bytes=images.readSubmissionStaging(asset);
            if (authorizePreview(actor,id,asset)!=before) throw SubmissionErrors.conflict();
            return bytes;
        } catch (ImageAssetService.PromotionRejected conflict) {
            throw SubmissionErrors.conflict();
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private long authorizePreview(long actor, UUID id, UUID asset) {
        access.requireCurrent(actor);
        var head=reviews.find(id,false).filter(h -> "PENDING".equals(h.status())).orElseThrow(SubmissionErrors::missing);
        var edit=state.byId(asset).filter(e -> e.ready() && e.submission().equals(head.id())).orElseThrow(SubmissionErrors::missing);
        if (state.stopped(edit.root())) throw SubmissionErrors.missing();
        if (edit.source()!=null && !state.selected(head.id(),head.revision()).filter(asset::equals).isPresent()
                && !edit.source().toString().equals(reviews.current(head).attachmentId())
                && !state.selected(head.id(),head.revision()).filter(edit.source()::equals).isPresent())
            throw SubmissionErrors.conflict();
        return head.version();
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void stop(long actor, Stop stop) {
        policy.require();
        access.lockCurrent(actor);
        if (stop.asset()==null || stop.reason()==null || !java.util.Set.of("RIGHTS","PRIVACY","REPORT").contains(stop.reason())
                || (stop.sakeNo()!=null && stop.sakeNo()<1)) throw SubmissionInput.invalid("asset/sakeNo/reason");
        catalog.lockWrites();
        String asset=stop.asset().toString();
        if (sql.sql("SELECT id FROM IMAGE_ASSET WHERE id=?").param(asset).query(String.class).optional().isEmpty())
            throw SubmissionErrors.missing();
        UUID root=state.root(stop.asset());
        state.lockRoot(root);
        var activeCatalogImages = catalogLinksBeingStopped(stop,root);
        if (stop.sakeNo()!=null) {
            if (!sql.sql("SELECT EXISTS(SELECT 1 FROM SAKE_IMAGE WHERE sake_no=? AND asset_id=?)")
                    .params(stop.sakeNo(),asset).query(Boolean.class).single()) throw SubmissionErrors.missing();
            stopRecord(asset,stop.sakeNo(),stop.reason(),actor);
            sql.sql("UPDATE SAKE_IMAGE SET withdrawn_at=UTC_TIMESTAMP(6) WHERE sake_no=? AND asset_id=? AND withdrawn_at IS NULL")
                    .params(stop.sakeNo(),asset).update();
        } else {
            boolean inserted=stopRecord(root.toString(),0,stop.reason(),actor);
            if (inserted && sql.sql("""
                    SELECT EXISTS(SELECT 1 FROM IMAGE_ASSET a WHERE a.id=? AND (NOT erasure_sealed
                        OR EXISTS(SELECT 1 FROM SAKE_IMAGE s WHERE s.asset_id=a.id)))
                    """).param(root.toString()).query(Boolean.class).single()) {
                publication.recordRights(root,ImagePublicationService.Decision.REVOKED,"ugc-stop:"+stop.reason(),"member:"+actor,null,null);
            }
            sql.sql("""
                    UPDATE SAKE_IMAGE s JOIN IMAGE_ASSET a ON a.id=s.asset_id SET s.withdrawn_at=UTC_TIMESTAMP(6)
                    WHERE (a.id=? OR a.ugc_root_asset_id=?) AND s.withdrawn_at IS NULL
                    """).params(root.toString(),root.toString()).update();
        }
        for (var link : activeCatalogImages) {
            sakeHistory.append(link.sake(),actor,SakeChangeHistory.Origin.ADMIN_IMAGE,null,java.util.Map.of(
                    "primaryImage",new SakeChangeHistory.Change(link.asset(),null),
                    "imageRights",new SakeChangeHistory.Change(link.grant(),null),
                    "imageReason",new SakeChangeHistory.Change(null,stop.reason())));
        }
    }

    private record CatalogLink(long sake, String asset, long grant) {}

    private java.util.List<CatalogLink> catalogLinksBeingStopped(Stop stop, UUID root) {
        // 상품 이미지 작업에서 공개된 링크만 V30 상품 이력에 남긴다.
        var base = """
                SELECT p.sake_no,p.asset_id,p.rights_event_id FROM SAKE_IMAGE p
                JOIN IMAGE_ASSET a ON a.id=p.asset_id
                JOIN SAKE_IMAGE_CHANGE_JOB j ON j.id=a.id AND j.state='PUBLISHED'
                WHERE p.active_primary_sake IS NOT NULL AND
                """;
        var query = stop.sakeNo() == null
                ? sql.sql(base + "(a.id=? OR a.ugc_root_asset_id=?)").params(root.toString(),root.toString())
                : sql.sql(base + "p.sake_no=? AND p.asset_id=?").params(stop.sakeNo(),stop.asset().toString());
        return query.query((rs,n) -> new CatalogLink(rs.getLong(1),rs.getString(2),rs.getLong(3))).list();
    }

    private boolean stopRecord(String asset, long sake, String reason, long actor) {
        return sql.sql("INSERT IGNORE INTO UGC_IMAGE_STOP (root_or_asset,sake_no,reason_code,actor_no) VALUES (?,?,?,?)")
                .params(asset,sake,reason,actor).update()==1;
    }

    private AdminReviewRepository.Head locked(long actor, UUID id, Long version) {
        var owner=reviews.find(id,false).orElseThrow(SubmissionErrors::missing).owner();
        if (!access.lockApproval(actor,owner)) throw SubmissionErrors.conflict();
        var head=reviews.find(id,true).orElseThrow(SubmissionErrors::missing);
        verifyHead(head,version);
        jobs.requireInactive(head.id());
        return head;
    }

    private static void verifyHead(AdminReviewRepository.Head head, Long version) {
        if (version==null || version<0) throw SubmissionInput.invalid("expectedVersion");
        if (!"PENDING".equals(head.status()) || version!=head.version()) throw SubmissionErrors.conflict();
    }

    private Preview receipt(UUID id) {
        return new Preview(id,state.verifiedHash(id).orElseThrow(SubmissionErrors::conflict),ImageTransform.CATALOG_VERSION);
    }

    private static org.springframework.web.server.ResponseStatusException unavailable() {
        return SubmissionErrors.error(503,"이미지 저장을 확인할 수 없습니다. 같은 요청 키로 다시 시도해 주세요.");
    }
}
