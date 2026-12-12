package com.sakezuki.backend.ugc;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

@Repository
class ReviewImageState {
    private final JdbcClient sql;

    ReviewImageState(JdbcClient sql) { this.sql = sql; }

    record Edit(UUID id, String submission, int base, Long actor, UUID source, UUID root, String hash,
                String spec, boolean ready, long generation, boolean leased) {}

    private static final String EDIT_SQL = """
            SELECT e.*, COALESCE(e.lease_until>UTC_TIMESTAMP(6),FALSE) AS leased
            FROM SUBMISSION_IMAGE_EDIT e
            """;

    Optional<Edit> byId(UUID id) {
        return sql.sql(EDIT_SQL + " WHERE id=?").param(id.toString()).query(ReviewImageState::edit).optional();
    }

    Optional<Edit> byKey(long actor, UUID key) {
        return sql.sql(EDIT_SQL + " WHERE actor_no=? AND request_key=?").params(actor,key.toString())
                .query(ReviewImageState::edit).optional();
    }

    Optional<Edit> byFingerprint(String submission, String fingerprint) {
        return sql.sql(EDIT_SQL + " WHERE submission_id=? AND fingerprint=?").params(submission,fingerprint)
                .query(ReviewImageState::edit).optional();
    }

    Optional<UUID> selected(String submission, int revision) {
        return sql.sql("SELECT asset_id FROM SUBMISSION_IMAGE_SELECTION WHERE submission_id=? AND revision_no=?")
                .params(submission,revision).query(String.class).optional().map(UUID::fromString);
    }

    void select(String submission, int revision, UUID asset) {
        sql.sql("INSERT INTO SUBMISSION_IMAGE_SELECTION (submission_id,revision_no,asset_id) VALUES (?,?,?)")
                .params(submission,revision,asset.toString()).update();
    }

    void insert(UUID id, AdminReviewRepository.Head head, long actor, UUID key, String fingerprint, UUID source,
                UUID root, String hash, String spec, String reason) {
        // 넉넉한 상한은 준비 중인 객체와 저장 응답 유실 건도 포함한다.
        if (sql.sql("SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT WHERE submission_id=?")
                .param(head.id()).query(Long.class).single() >= 24
                || sql.sql("SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT WHERE actor_no=? AND created_at>UTC_TIMESTAMP(6)-INTERVAL 1 MINUTE")
                .param(actor).query(Long.class).single() >= 8)
            throw SubmissionErrors.error(429,"이미지 편집 한도에 도달했습니다.");
        sql.sql("""
                INSERT INTO SUBMISSION_IMAGE_EDIT
                    (id,submission_id,base_revision,actor_no,request_key,fingerprint,source_id,root_id,input_hash,edit_spec,reason,lease_until)
                VALUES (?,?,?,?,?,?,?,?,?,CAST(? AS JSON),?,UTC_TIMESTAMP(6)+INTERVAL 4 MINUTE)
                """).params(id.toString(),head.id(),head.revision(),actor,key.toString(),fingerprint,
                source==null ? null : source.toString(),root.toString(),hash,spec,reason).update();
    }

    void reclaim(Edit edit) {
        sql.sql("UPDATE SUBMISSION_IMAGE_EDIT SET generation=generation+1,lease_until=UTC_TIMESTAMP(6)+INTERVAL 4 MINUTE WHERE id=?")
                .param(edit.id().toString()).update();
    }

    void ready(Edit edit) {
        if (sql.sql("UPDATE SUBMISSION_IMAGE_EDIT SET ready=TRUE,lease_until=NULL WHERE id=? AND generation=? AND lease_until>UTC_TIMESTAMP(6)")
                .params(edit.id().toString(),edit.generation()).update()!=1) throw SubmissionErrors.conflict();
    }

    void release(Edit edit) {
        sql.sql("UPDATE SUBMISSION_IMAGE_EDIT SET lease_until=NULL WHERE id=? AND generation=? AND NOT ready")
                .params(edit.id().toString(),edit.generation()).update();
    }

    UUID root(UUID asset) {
        return sql.sql("SELECT COALESCE(ugc_root_asset_id,id) FROM IMAGE_ASSET WHERE id=?")
                .param(asset.toString()).query(String.class).optional().map(UUID::fromString).orElse(asset);
    }

    void lockRoot(UUID root) {
        sql.sql("SELECT id FROM IMAGE_ASSET WHERE id=? FOR UPDATE").param(root.toString()).query(String.class).optional();
    }

    boolean explicitlyStopped(UUID root) {
        return sql.sql("SELECT EXISTS(SELECT 1 FROM UGC_IMAGE_STOP WHERE root_or_asset=? AND sake_no=0)")
                .param(root.toString()).query(Boolean.class).single();
    }

    boolean stopped(UUID root) {
        return sql.sql("""
                SELECT EXISTS(SELECT 1 FROM UGC_IMAGE_STOP WHERE root_or_asset=? AND sake_no=0)
                    OR EXISTS(SELECT 1 FROM IMAGE_RIGHTS_EVENT e WHERE e.asset_id=?
                        AND e.id=(SELECT MAX(h.id) FROM IMAGE_RIGHTS_EVENT h WHERE h.asset_id=e.asset_id)
                        AND (e.decision IN ('DENIED','REVOKED') OR e.valid_until<=UTC_TIMESTAMP(6)))
                """).params(root.toString(),root.toString()).query(Boolean.class).single();
    }

    Optional<String> verifiedHash(UUID asset) {
        return sql.sql("SELECT sha256 FROM UGC_VERIFIED_STAGING WHERE asset_id=?")
                .param(asset.toString()).query(String.class).optional();
    }

    record License(String policy, LocalDateTime acceptedAt, LocalDateTime expiresAt, int scope) {}
    static final int STORE = 1, COPY = 2, PUBLISH = 4, CORRECT = 8, EDIT = 16, CONTINUE_AFTER_WITHDRAWAL = 32;
    static final int COMMON_SCOPE = STORE | COPY | PUBLISH | CONTINUE_AFTER_WITHDRAWAL;

    License accept(String submission, int revision, String material, UUID source, String policy, int scope, int validDays) {
        sql.sql("""
                INSERT INTO SUBMISSION_MATERIAL_LICENSE (submission_id,revision_no,material,source_asset_id,policy_version,scope_flags,valid_until)
                VALUES (?,?,?,?,?,?,IF(?=0,NULL,UTC_TIMESTAMP(6)+INTERVAL ? DAY)) ON DUPLICATE KEY UPDATE accepted_at=accepted_at
                """).params(submission,revision,material,source==null ? null : source.toString(),policy,scope,validDays,validDays).update();
        return sql.sql("""
                SELECT policy_version,accepted_at,valid_until,scope_flags FROM SUBMISSION_MATERIAL_LICENSE
                WHERE submission_id=? AND revision_no=? AND material=? AND policy_version=?
                """).params(submission,revision,material,policy).query(ReviewImageState::license).single();
    }

    Optional<License> imageLicense(String submission, int revision, UUID root, String policy) {
        return sql.sql("""
                SELECT policy_version,accepted_at,valid_until,scope_flags FROM SUBMISSION_MATERIAL_LICENSE
                WHERE submission_id=? AND revision_no<=? AND material='IMAGE' AND source_asset_id=? AND policy_version=?
                  AND (scope_flags & ?)=? AND (valid_until IS NULL OR valid_until>UTC_TIMESTAMP(6))
                ORDER BY revision_no DESC LIMIT 1
                """).params(submission,revision,root.toString(),policy,PUBLISH | EDIT,PUBLISH | EDIT).query(ReviewImageState::license).optional();
    }

    private static License license(java.sql.ResultSet r, int row) throws java.sql.SQLException {
        return new License(r.getString(1),r.getObject(2,LocalDateTime.class),r.getObject(3,LocalDateTime.class),r.getInt(4));
    }

    private static Edit edit(java.sql.ResultSet r, int row) throws java.sql.SQLException {
        String source = r.getString("source_id");
        return new Edit(UUID.fromString(r.getString("id")),r.getString("submission_id"),r.getInt("base_revision"),
                r.getObject("actor_no",Long.class),source==null ? null : UUID.fromString(source),
                UUID.fromString(r.getString("root_id")),r.getString("input_hash"),r.getString("edit_spec"),
                r.getBoolean("ready"),r.getLong("generation"),r.getBoolean("leased"));
    }
}
