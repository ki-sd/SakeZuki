package com.sakezuki.backend.auth.withdrawal;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class WithdrawalScrub {
    private final JdbcTemplate db;
    private final InitialBenefit benefit;
    private final WithdrawalPolicy policy;

    public void requireIntakeAvailable() {
        if (!policy.enabled()) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "현재 탈퇴 요청을 접수할 수 없습니다.");
    }

    public void onConfirmed(long member, long confirmed) {
        requireIntakeAvailable();
        long benefitUntil = policy.deadline(confirmed, policy.benefitDays());
        db.update("""
                UPDATE MEMBER_WITHDRAWAL SET policy_version=?,benefit_until=?,evidence_until=?,physical_delete_after_epoch=?
                WHERE member_no=?
                """, policy.version(), benefitUntil, policy.deadline(confirmed, policy.evidenceDays()),
                policy.deadline(confirmed, policy.targetDays()), member);
        scrub(member, benefitUntil);
    }

    // 같은 트랜잭션에서 연결의 최소 지급 이력을 확정한 뒤 원문을 제거한다.
    void scrub(long member, long benefitUntil) {
        benefit.withdrawing(member, benefitUntil);
        db.update("""
                UPDATE MEMBER SET email=NULL,phone=NULL,password=NULL,name='',address1=NULL,address2=NULL,phone_verified_at=NULL
                WHERE no=? AND status='WITHDRAWN'
                """, member);
        for (String table : new String[]{"SOCIAL_ACCOUNT","IDENTITY_CLAIM","IDENTITY_CHALLENGE",
                "ACCOUNT_SECURITY_INTENT","ACCOUNT_SECURITY_RATE","ONBOARDING_RATE_LIMIT","ONBOARDING_VERIFICATION_ATTEMPT",
                "MEMBER_ONBOARDING","AUTH_TOKEN_FAMILY"}) {
            db.update("DELETE FROM " + table + " WHERE member_no=?", member);
        }
        db.update("UPDATE RECOMMEND_REQUEST SET input_value=NULL,result_snapshot=NULL WHERE member_no=?", member);
    }
}
