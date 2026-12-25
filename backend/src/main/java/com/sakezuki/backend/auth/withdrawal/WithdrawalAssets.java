package com.sakezuki.backend.auth.withdrawal;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class WithdrawalAssets {
    record ObjectWork(long id, UUID asset, String area, String key) {}

    private final JdbcTemplate db;

    boolean detach(WithdrawalQueue.Lease work) {
        long member = work.member();
        db.queryForList("SELECT id FROM CATALOG_IMAGE_RUN WHERE owner_no=? ORDER BY id FOR UPDATE", String.class, member);
        if (exists("""
                SELECT EXISTS(SELECT 1 FROM CATALOG_IMAGE_JOB j JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
                    WHERE r.owner_no=? AND j.state='RUNNING')
                """, member)) return false;
        db.update("UPDATE CATALOG_IMAGE_RUN SET state='REVOKED',generation=generation+1 WHERE owner_no=?", member);

        var assets = db.queryForList("""
                SELECT a.id FROM IMAGE_ASSET a
                WHERE EXISTS(SELECT 1 FROM SUBMISSION_IMAGE_EDIT e JOIN CATALOG_SUBMISSION s ON s.id=e.submission_id
                        WHERE s.owner_no=? AND e.id=a.id)
                   OR (a.source_type='USER_SUBMISSION' AND EXISTS(SELECT 1 FROM SUBMISSION_ATTACHMENT s
                    WHERE s.owner_no=? AND s.id=a.id AND a.evidence_ref=CONCAT('submission-upload:',s.id)))
                   OR (a.source_type='SAKE_GUIDE' AND EXISTS(SELECT 1 FROM CATALOG_IMAGE_JOB j
                    JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id WHERE j.asset_id=a.id AND r.owner_no=?))
                ORDER BY a.id FOR UPDATE
                """, String.class, member, member, member);

        // 제보 원본에서 공개 카탈로그를 분리한 뒤 역참조부터 해제한다.
        db.update("""
                INSERT INTO MEMBER_WITHDRAWAL_EVIDENCE(lifecycle_id,category,evidence_id,facts,expires_epoch)
                SELECT ?,'CATALOG_APPROVAL',p.submission_id,JSON_OBJECT('sake',p.sake_no,'at',p.created_at),?
                FROM SUBMISSION_APPROVAL p JOIN CATALOG_SUBMISSION s ON s.id=p.submission_id WHERE s.owner_no=? OR p.actor_no=?
                """, work.lifecycleId(), work.evidenceUntil(), member, member);
        for (String source : new String[]{"SAKE_SOURCE", "BREWERY_SOURCE", "BRAND_SOURCE"}) {
            db.update("""
                    UPDATE %s p JOIN CATALOG_SUBMISSION s
                        ON p.evidence_ref LIKE CONCAT('submission:',s.id,'/revision:%%')
                    SET p.canonical_url=NULL,p.evidence_ref=CONCAT('withdrawn-submission:',s.id)
                    WHERE p.source_system='USER_SUBMISSION' AND s.owner_no=?
                    """.formatted(source), member);
        }
        db.update("""
                DELETE j FROM SUBMISSION_IMAGE_APPROVAL_JOB j JOIN CATALOG_SUBMISSION s ON s.id=j.submission_id
                WHERE s.owner_no=? OR j.actor_no=? OR j.cancelled_by=?
                """, member, member, member);
        db.update("""
                DELETE d FROM SUBMISSION_REVIEW_DECISION d JOIN CATALOG_SUBMISSION s ON s.id=d.submission_id
                WHERE s.owner_no=? OR d.actor_no=?
                """, member, member);
        db.update("DELETE p FROM SUBMISSION_APPROVAL p JOIN CATALOG_SUBMISSION s ON s.id=p.submission_id WHERE s.owner_no=?", member);
        db.update("UPDATE SUBMISSION_APPROVAL SET actor_no=NULL,reason='' WHERE actor_no=?", member);
        db.update("DELETE e FROM SUBMISSION_EVENT e JOIN CATALOG_SUBMISSION s ON s.id=e.submission_id WHERE s.owner_no=?", member);
        db.update("UPDATE SUBMISSION_EVENT SET actor_no=NULL,reason='' WHERE actor_no=?", member);
        db.update("UPDATE SUBMISSION_REVISION SET author_no=NULL WHERE author_no=?", member);
        db.update("""
                DELETE l FROM SUBMISSION_MATERIAL_LICENSE l JOIN CATALOG_SUBMISSION s ON s.id=l.submission_id WHERE s.owner_no=?
                """, member);
        db.update("""
                DELETE p FROM SUBMISSION_IMAGE_SELECTION p JOIN CATALOG_SUBMISSION s ON s.id=p.submission_id WHERE s.owner_no=?
                """, member);
        db.update("""
                DELETE e FROM SUBMISSION_IMAGE_EDIT e JOIN CATALOG_SUBMISSION s ON s.id=e.submission_id WHERE s.owner_no=?
                """, member);
        db.update("DELETE FROM SUBMISSION_IMAGE_EDIT_REQUEST WHERE actor_no=?", member);
        // 관리자 탈퇴는 다른 작성자의 제보와 승인된 공개 자료를 보존한다.
        db.update("UPDATE SUBMISSION_IMAGE_EDIT SET actor_no=NULL,reason='' WHERE actor_no=?", member);
        db.update("UPDATE UGC_IMAGE_STOP SET actor_no=NULL WHERE actor_no=?", member);
        db.update("UPDATE CATALOG_SUBMISSION SET current_revision_no=NULL WHERE owner_no=?", member);
        // 리비전 자기 참조는 번호 역순으로 제거해야 한다.
        var revisions = db.query("""
                SELECT r.submission_id,r.revision_no FROM SUBMISSION_REVISION r
                JOIN CATALOG_SUBMISSION s ON s.id=r.submission_id WHERE s.owner_no=?
                ORDER BY r.submission_id,r.revision_no DESC
                """, (row, i) -> new Object[]{row.getString(1),row.getInt(2)}, member);
        for (var revision : revisions) db.update("DELETE FROM SUBMISSION_REVISION WHERE submission_id=? AND revision_no=?", revision);
        db.update("DELETE FROM SUBMISSION_ATTACHMENT WHERE owner_no=?", member);
        db.update("DELETE FROM CATALOG_SUBMISSION WHERE owner_no=?", member);

        for (String asset : assets) {
            boolean privateRun = exists("SELECT EXISTS(SELECT 1 FROM CATALOG_IMAGE_JOB WHERE asset_id=?)", asset);
            boolean hasPublication = exists("SELECT EXISTS(SELECT 1 FROM SAKE_IMAGE WHERE asset_id=?)", asset);
            if (privateRun && hasPublication) continue;
            if (privateRun) db.update("DELETE FROM CATALOG_IMAGE_JOB WHERE asset_id=?", asset);
            // 공개 링크가 생긴 적 있는 delivery·권리 증적은 검토용으로 분리 보존한다.
            db.update("""
                    UPDATE IMAGE_ASSET SET erasure_sealed=TRUE,evidence_ref=CONCAT('withdrawn-asset:',id) WHERE id=?
                    """, asset);
            db.update("""
                    INSERT INTO MEMBER_OBJECT_ERASURE(member_no,asset_id,storage_area,object_key)
                    SELECT ?,asset_id,IF(? AND storage_area='DELIVERY','PRIVATE_DELIVERY',storage_area),object_key
                    FROM IMAGE_OBJECT o WHERE o.asset_id=?
                      AND NOT EXISTS(SELECT 1 FROM SAKE_IMAGE p WHERE p.object_id=o.id)
                      AND NOT EXISTS(SELECT 1 FROM SUBMISSION_IMAGE_APPROVAL_JOB j WHERE j.staging_object_id=o.id OR j.delivery_object_id=o.id)
                    """, member, privateRun, asset);
            if (!hasPublication) db.update("DELETE FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", asset);
        }
        db.update("UPDATE CATALOG_IMAGE_RUN SET owner_no=NULL,approved_by='withdrawn' WHERE owner_no=?", member);
        db.update("""
                UPDATE IMAGE_RIGHTS_EVENT SET decided_by='withdrawn'
                WHERE decided_by=CONCAT('member:',?) OR decided_by LIKE CONCAT('IMG-04:%:owner:',?)
                """, member, member);
        return true;
    }

    ObjectWork next(long member) {
        return db.query("""
                SELECT id,asset_id,storage_area,object_key FROM MEMBER_OBJECT_ERASURE
                WHERE member_no=? AND NOT erased ORDER BY id LIMIT 1
                """, (row, i) -> new ObjectWork(row.getLong(1), UUID.fromString(row.getString(2)), row.getString(3),
                row.getString(4)), member).stream().findFirst().orElse(null);
    }

    boolean eligible(ObjectWork object) {
        return exists("""
                SELECT EXISTS(SELECT 1 FROM MEMBER_OBJECT_ERASURE e JOIN IMAGE_ASSET a ON a.id=e.asset_id
                    JOIN IMAGE_OBJECT o ON o.asset_id=a.id AND o.object_key=e.object_key
                      AND o.storage_area=IF(e.storage_area='PRIVATE_DELIVERY','DELIVERY',e.storage_area)
                    WHERE e.id=? AND NOT e.erased AND a.erasure_sealed
                      AND e.object_key=CONCAT('asset/',a.id,'/',a.transform_version,'/',a.transformed_sha256,
                        IF(a.transformed_mime='image/png','.png','.jpg'))
                      AND NOT EXISTS(SELECT 1 FROM SAKE_IMAGE p WHERE p.object_id=o.id)
                      AND NOT EXISTS(SELECT 1 FROM SUBMISSION_IMAGE_APPROVAL_JOB j
                        WHERE j.staging_object_id=o.id OR j.delivery_object_id=o.id)
                      AND NOT EXISTS(SELECT 1 FROM CATALOG_IMAGE_JOB j WHERE j.delivery_id=o.id)
                      AND NOT EXISTS(SELECT 1 FROM SAKE_IMAGE_CHANGE_JOB j WHERE j.id=a.id
                          AND j.state IN ('UPLOAD','REVIEW','APPROVED')))
                """, object.id());
    }

    void erased(ObjectWork object) {
        db.update("""
                DELETE FROM IMAGE_OBJECT WHERE asset_id=? AND object_key=?
                    AND storage_area=IF(?='PRIVATE_DELIVERY','DELIVERY',?)
                """, object.asset().toString(), object.key(), object.area(), object.area());
        db.update("UPDATE MEMBER_OBJECT_ERASURE SET erased=TRUE WHERE id=?", object.id());
        db.update("""
                DELETE FROM IMAGE_ASSET WHERE id=? AND erasure_sealed
                    AND NOT EXISTS(SELECT 1 FROM IMAGE_OBJECT o WHERE o.asset_id=IMAGE_ASSET.id)
                    AND NOT EXISTS(SELECT 1 FROM IMAGE_RIGHTS_EVENT r WHERE r.asset_id=IMAGE_ASSET.id)
                """, object.asset().toString());
    }

    private boolean exists(String sql, Object... values) {
        return Boolean.TRUE.equals(db.queryForObject(sql, Boolean.class, values));
    }
}
