package com.sakezuki.backend.auth.withdrawal;

import com.sakezuki.backend.credit.CreditTransactions;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class WithdrawalCleanup {
    private final JdbcTemplate db;
    private final WithdrawalScrub scrub;
    private final WithdrawalQueue queue;
    private final WithdrawalAssets assets;
    private final CreditTransactions credits;
    private final WithdrawalPolicy policy;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WithdrawalAssets.ObjectWork step(WithdrawalQueue.Lease work) {
        // 회원을 먼저 잠가 기존 로그인·추천·제보 작업과 같은 순서에서 상태를 확인한다.
        var states = db.queryForList("SELECT status FROM MEMBER WHERE no=? AND lifecycle_id=? FOR UPDATE",
                String.class, work.member(), work.lifecycleId());
        if (!queue.owned(work)) return null;
        if (!states.equals(List.of("WITHDRAWN"))) throw new IllegalStateException("Invalid withdrawal member");
        long now = queue.now();
        switch (work.stage()) {
            case SCRUB -> {
                scrub.scrub(work.member(), work.benefitUntil());
                queue.advance(work, WithdrawalQueue.Stage.SETTLE, 0);
            }
            case SETTLE -> {
                if (!credits.settleWithdrawal(work.member(), now)) {
                    queue.advance(work, work.stage(), 30);
                    return null;
                }
                db.update("DELETE FROM RECOMMEND_REQUEST WHERE member_no=?", work.member());
                if (!assets.detach(work)) {
                    queue.advance(work, work.stage(), 60);
                    return null;
                }
                archive(work);
                queue.advance(work, WithdrawalQueue.Stage.OBJECTS, 0);
            }
            case OBJECTS -> {
                var object = assets.next(work.member());
                if (object != null) return object;
                queue.advance(work, WithdrawalQueue.Stage.FINISH, 0);
            }
            case FINISH -> finish(work, now);
            case DONE -> throw new IllegalStateException("Finished withdrawal cannot be claimed");
        }
        return null;
    }

    @Transactional
    public boolean validateObject(WithdrawalQueue.Lease work, WithdrawalAssets.ObjectWork object) {
        if (!queue.owned(work)) return false;
        if (!assets.eligible(object)) throw new IllegalStateException("Object has an unexpected reference");
        return true;
    }

    @Transactional
    public void objectErased(WithdrawalQueue.Lease work, WithdrawalAssets.ObjectWork object) {
        if (!queue.owned(work)) return;
        if (!assets.eligible(object)) throw new IllegalStateException("Object has an unexpected reference");
        assets.erased(object);
        queue.advance(work, WithdrawalQueue.Stage.OBJECTS, 0);
    }

    private void archive(WithdrawalQueue.Lease work) {
        long member = work.member();
        var id = work.lifecycleId();
        long until = work.evidenceUntil();
        db.update("""
                INSERT INTO MEMBER_WITHDRAWAL_EVIDENCE(lifecycle_id,category,evidence_id,facts,expires_epoch)
                SELECT ?,'CREDIT',CAST(l.id AS CHAR),JSON_OBJECT('kind',l.kind,'delta',l.delta,'balance',l.balance_after,
                    'at',l.created_at_epoch,'source',g.source),?
                FROM CREDIT_LEDGER l LEFT JOIN CREDIT_GRANT g ON g.id=l.credit_grant_id AND g.member_no=l.member_no
                WHERE l.member_no=?
                """, id, until, member);
        db.update("""
                INSERT INTO MEMBER_WITHDRAWAL_EVIDENCE(lifecycle_id,category,evidence_id,facts,expires_epoch)
                SELECT ?,'ADMIN',CAST(id AS CHAR),JSON_OBJECT('operation',operation,'reason',reason,'before',before_status,
                    'after',after_status,'beforeClass',before_class,'afterClass',after_class,'revoked',revoked_count,'at',occurred_epoch),?
                FROM MEMBER_ADMIN_AUDIT WHERE actor_no=? OR target_no=?
                """, id, until, member, member);
        db.update("""
                INSERT INTO MEMBER_WITHDRAWAL_EVIDENCE(lifecycle_id,category,evidence_id,facts,expires_epoch)
                SELECT ?,'SECURITY',CAST(no AS CHAR),JSON_OBJECT('operation',operation,'outcome',outcome,'at',event_epoch),?
                FROM ACCOUNT_SECURITY_AUDIT WHERE member_no=?
                """, id, until, member);
        db.update("""
                INSERT INTO MEMBER_WITHDRAWAL_EVIDENCE(lifecycle_id,category,evidence_id,facts,expires_epoch)
                SELECT ?,'CONSENT','current',JSON_OBJECT('terms',terms_version,'privacy',privacy_version,'at',consented_at_epoch),?
                FROM MEMBER_VERIFICATION WHERE member_no=?
                """, id, until, member);
        db.update("DELETE FROM MEMBER_ADMIN_AUDIT WHERE actor_no=? OR target_no=?", member, member);
        for (String table : List.of("CREDIT_LEDGER","CREDIT_ACCOUNT","MEMBER_VERIFICATION","ACCOUNT_SECURITY_AUDIT",
                "MEMBER_AUTHORITY","MEMBER_GRADE")) {
            db.update("DELETE FROM " + table + " WHERE member_no=?", member);
        }
    }

    private void finish(WithdrawalQueue.Lease work, long now) {
        if (assets.next(work.member()) != null) throw new IllegalStateException("Unfinished object work");
        // FK가 남으면 트랜잭션 전체가 실패하고 이전 체크포인트에서 재처리한다.
        if (db.update("DELETE FROM MEMBER WHERE no=? AND lifecycle_id=? AND status='WITHDRAWN'", work.member(),
                work.lifecycleId()) != 1) throw new IllegalStateException("Withdrawal member was not removed");
        db.update("DELETE FROM MEMBER_OBJECT_ERASURE WHERE member_no=? AND erased", work.member());
        db.update("UPDATE MEMBER_WITHDRAWAL SET restore_until=? WHERE member_no=?",
                policy.deadline(now, policy.backupDays()), work.member());
        queue.advance(work, WithdrawalQueue.Stage.DONE, 0);
    }
}
