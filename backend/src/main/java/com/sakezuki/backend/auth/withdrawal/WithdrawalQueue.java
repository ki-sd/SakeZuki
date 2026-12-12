package com.sakezuki.backend.auth.withdrawal;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class WithdrawalQueue {
    enum Stage { SCRUB, SETTLE, OBJECTS, FINISH, DONE }
    record Lease(long member, String lifecycleId, String owner, long generation, int attempts, Stage stage,
                 long confirmed, long evidenceUntil, long benefitUntil) {}
    private final JdbcTemplate db;
    private final WithdrawalPolicy policy;
    static final int MAX_ATTEMPTS = 8;
    static final int LEASE_SECONDS = 120;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Lease claim() {
        long now = now();
        // 다른 슬롯의 선점은 건너뛰고, 만료된 실행은 세대를 올려 새 작업으로 인수한다.
        var candidates = db.query("""
                SELECT member_no,lifecycle_id,generation,attempts,stage,confirmed_epoch,evidence_until,benefit_until
                FROM MEMBER_WITHDRAWAL FORCE INDEX (withdrawal_due) WHERE due_epoch<=? AND stage<>'DONE' AND attempts<? AND
                    (cleanup_status IN ('PENDING','FAILED') OR (cleanup_status='RUNNING' AND lease_until<=?))
                ORDER BY due_epoch,member_no LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, i) -> new Lease(row.getLong(1), row.getString(2), UUID.randomUUID().toString(),
                row.getLong(3) + 1, row.getInt(4) + 1, Stage.valueOf(row.getString(5)), row.getLong(6),
                row.getLong(7), row.getLong(8)), now, MAX_ATTEMPTS, now);
        if (candidates.isEmpty()) return null;
        var work = candidates.getFirst();
        long until = work.evidenceUntil == 0 ? policy.deadline(work.confirmed, policy.evidenceDays()) : work.evidenceUntil;
        long benefitUntil = work.benefitUntil == 0 ? policy.deadline(work.confirmed, policy.benefitDays()) : work.benefitUntil;
        db.update("""
                UPDATE MEMBER_WITHDRAWAL SET cleanup_status='RUNNING',lease_owner=?,lease_until=?,due_epoch=?,generation=?,attempts=?,
                    policy_version=COALESCE(policy_version,?),evidence_until=?,benefit_until=?,
                    physical_delete_after_epoch=COALESCE(physical_delete_after_epoch,?)
                WHERE member_no=?
                """, work.owner, now + LEASE_SECONDS, now + LEASE_SECONDS, work.generation, work.attempts, policy.version(), until,
                benefitUntil, policy.deadline(work.confirmed, policy.targetDays()), work.member);
        return new Lease(work.member, work.lifecycleId, work.owner, work.generation, work.attempts, work.stage,
                work.confirmed, until, benefitUntil);
    }

    long now() { return db.queryForObject("SELECT UNIX_TIMESTAMP()", Long.class); }

    boolean owned(Lease work) {
        return !db.queryForList("""
                SELECT member_no FROM MEMBER_WITHDRAWAL WHERE member_no=? AND lifecycle_id=? AND generation=? AND lease_owner=?
                    AND cleanup_status='RUNNING' AND lease_until>UNIX_TIMESTAMP() FOR UPDATE
                """, Long.class, work.member, work.lifecycleId, work.generation, work.owner).isEmpty();
    }

    void advance(Lease work, Stage stage, int delay) {
        db.update("""
                UPDATE MEMBER_WITHDRAWAL SET stage=?,cleanup_status=?,
                    due_epoch=IF(?='DONE',9223372036854775807,UNIX_TIMESTAMP()+?),attempts=0,
                    lease_owner=NULL,lease_until=NULL,failure_code=NULL,
                    completed_epoch=IF(?='DONE',UNIX_TIMESTAMP(),NULL)
                WHERE member_no=? AND generation=? AND lease_owner=?
                """, stage.name(), stage == Stage.DONE ? "COMPLETED" : "PENDING", stage.name(), delay, stage.name(),
                work.member, work.generation, work.owner);
    }

    @Transactional
    public void retry(Lease work, String code) {
        if (!owned(work)) return;
        int delay = Math.min(3600, 30 << Math.min(work.attempts - 1, 7));
        db.update("""
                UPDATE MEMBER_WITHDRAWAL SET cleanup_status='FAILED',failure_code=?,
                    due_epoch=IF(attempts>=?,9223372036854775807,UNIX_TIMESTAMP()+?),
                    lease_owner=NULL,lease_until=NULL WHERE member_no=? AND generation=? AND lease_owner=?
                """, code, MAX_ATTEMPTS, delay, work.member, work.generation, work.owner);
    }

    @Transactional
    public void maintenance() {
        db.update("""
                UPDATE MEMBER_WITHDRAWAL SET cleanup_status='FAILED',failure_code='LEASE_EXHAUSTED',
                    lease_owner=NULL,lease_until=NULL,due_epoch=9223372036854775807
                WHERE cleanup_status='RUNNING' AND attempts>=? AND lease_until<=UNIX_TIMESTAMP()
                """, MAX_ATTEMPTS);
        db.update("UPDATE MEMBER_WITHDRAWAL SET receipt_hash=NULL WHERE receipt_hash IS NOT NULL AND receipt_expires_epoch<=UNIX_TIMESTAMP() LIMIT 200");
        db.update("DELETE FROM MEMBER_WITHDRAWAL_EVIDENCE WHERE expires_epoch<=UNIX_TIMESTAMP() LIMIT 200");
        db.update("""
                DELETE FROM MEMBER_WITHDRAWAL WHERE cleanup_status='COMPLETED' AND receipt_hash IS NULL
                    AND restore_until IS NOT NULL AND restore_until<=UNIX_TIMESTAMP()
                    AND NOT EXISTS(SELECT 1 FROM MEMBER_OBJECT_ERASURE j WHERE j.member_no=MEMBER_WITHDRAWAL.member_no)
                LIMIT 200
                """);
    }
}
