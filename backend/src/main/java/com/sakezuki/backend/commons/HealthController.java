package com.sakezuki.backend.commons;

import lombok.RequiredArgsConstructor;
import com.sakezuki.backend.config.SharedSchema;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor
public class HealthController {
    private final JdbcTemplate database;
    private final com.sakezuki.backend.auth.account.MemberLifecycleProperties lifecycle;
    private final com.sakezuki.backend.auth.withdrawal.WithdrawalPolicy cleanup;
    private final com.sakezuki.backend.auth.withdrawal.InitialBenefit benefits;
    private final com.sakezuki.backend.auth.account.AccountSecurityProperties accountSecurity;
    private final com.sakezuki.backend.onboarding.TurnstileProperties turnstile;
    private final com.sakezuki.backend.credit.CreditProperties credits;
    private final ObjectProvider<SharedSchema> sharedSchema;
    private final com.sakezuki.backend.auth.SignupPolicy signupPolicy;
    private final com.sakezuki.backend.security.oauth.NaverOAuth naver;

    private final com.sakezuki.backend.recommend.examples.PublicRecommendationExamples examples;
    private final com.sakezuki.backend.ugc.ReviewImagePolicy reviewImages;
    private final com.sakezuki.backend.recommend.CandidateRecommendationPolicy recommendation;

    @GetMapping("/api/health/ready")
    public ResponseEntity<?> ready() {
        try {
            database.queryForObject("SELECT 1", Integer.class);
            sharedSchema.ifAvailable(SharedSchema::verify);
            database.queryForList("SELECT onboarding_signup FROM MEMBER LIMIT 1", Boolean.class);
            var identityColumns = database.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE() AND (
                        (TABLE_NAME = 'MEMBER' AND COLUMN_NAME = 'email' AND IS_NULLABLE = 'YES')
                        OR (TABLE_NAME = 'SOCIAL_ACCOUNT' AND COLUMN_NAME IN ('provider', 'provider_user_id')
                            AND COLLATION_NAME = 'utf8mb4_0900_bin' AND IS_NULLABLE = 'NO')
                    )
                    """, Integer.class);
            if (!Integer.valueOf(3).equals(identityColumns)) throw new IllegalStateException("Member identity schema is incompatible");
            database.queryForList("SELECT stage,version,experience_id,example_version,completed_epoch,onboarding_completed_epoch,completion_attempt_id,completion_progress_version FROM MEMBER_ONBOARDING LIMIT 0");
            database.queryForList("SELECT source,expires_at_epoch,remaining,daily_limited FROM CREDIT_GRANT LIMIT 0");
            database.queryForList("SELECT service_date,daily_limit,used FROM CREDIT_DAILY_USAGE LIMIT 0");
            database.queryForList("SELECT baseline_balance,baseline_ledger_id FROM CREDIT_RECONCILIATION LIMIT 0");
            database.queryForList("SELECT credit_grant_id,credit_service_date,debit_category,debit_cost FROM RECOMMEND_REQUEST LIMIT 0");
            database.queryForList("SELECT credit_grant_id,credit_service_date FROM CREDIT_LEDGER LIMIT 0");
            database.queryForList("SELECT attempt_id,progress_version,policy_id,state,token_hash,provider_key,sequence_no FROM ONBOARDING_VERIFICATION_ATTEMPT LIMIT 0");
            database.queryForList("SELECT member_no,operation,window_epoch,hits FROM ONBOARDING_RATE_LIMIT LIMIT 0");
            database.queryForList("SELECT id,family_id,state_hash,proof_until_epoch FROM ACCOUNT_SECURITY_INTENT LIMIT 0");
            database.queryForList("SELECT operation,outcome FROM ACCOUNT_SECURITY_AUDIT LIMIT 0");
            database.queryForList("SELECT member_no,operation,hits FROM ACCOUNT_SECURITY_RATE LIMIT 0");
            database.queryForList("SELECT login_method,login_connection_no,created_at_epoch,last_refresh_at_epoch,browser,operating_system,revoked_at_epoch,revoke_reason FROM AUTH_TOKEN_FAMILY LIMIT 0");
            database.queryForList("SELECT session_id FROM ACCOUNT_SECURITY_AUDIT LIMIT 0");
            database.queryForList("SELECT withdrawal_receipt_hash FROM ACCOUNT_SECURITY_INTENT LIMIT 0");
            database.queryForList("SELECT confirmed_epoch,cleanup_status,physical_delete_after_epoch FROM MEMBER_WITHDRAWAL LIMIT 0");
            database.queryForList("SELECT revoked_count FROM MEMBER_ADMIN_AUDIT LIMIT 0");
            database.queryForList("SELECT lifecycle_id,initial_benefit_limited FROM MEMBER LIMIT 0");
            database.queryForList("SELECT stage,generation,lease_owner FROM MEMBER_WITHDRAWAL LIMIT 0");
            database.queryForList("SELECT id,erased FROM MEMBER_OBJECT_ERASURE LIMIT 0");
            database.queryForList("SELECT lifecycle_id,expires_epoch FROM MEMBER_WITHDRAWAL_EVIDENCE LIMIT 0");
            database.queryForList("SELECT digest,key_version,member_lifecycle_id,expires_epoch FROM SOCIAL_INITIAL_BENEFIT LIMIT 0");
            database.queryForList("SELECT key_version,verifier FROM MEMBER_BENEFIT_KEY LIMIT 0");
            database.queryForList("SELECT erasure_sealed,ugc_root_asset_id FROM IMAGE_ASSET LIMIT 0");
            database.queryForList("SELECT selected_asset_id,material_policy_version FROM SUBMISSION_IMAGE_APPROVAL_JOB LIMIT 0");
            database.queryForList("SELECT generation,lease_until FROM SUBMISSION_IMAGE_EDIT LIMIT 0");
            database.queryForList("SELECT request_hash,edit_id FROM SUBMISSION_IMAGE_EDIT_REQUEST LIMIT 0");
            database.queryForList("SELECT asset_id FROM SUBMISSION_IMAGE_SELECTION LIMIT 0");
            database.queryForList("SELECT scope_flags,valid_until FROM SUBMISSION_MATERIAL_LICENSE LIMIT 0");
            database.queryForList("SELECT root_or_asset,sake_no FROM UGC_IMAGE_STOP LIMIT 0");
            database.queryForList("SELECT evaluation_namespace,food_key,generation,payload,expires_at FROM RECOMMEND_CANDIDATE_EVALUATION LIMIT 0");
            database.queryForList("SELECT id,sake_no,actor_no,origin,submission_id,changes,occurred_at FROM SAKE_CHANGE_HISTORY LIMIT 0");
            database.queryForList("SELECT id,state,generation FROM SAKE_IMAGE_CHANGE_JOB LIMIT 0");
            database.queryForList("SELECT account_class,admin_revision FROM MEMBER LIMIT 0");
            database.queryForList("SELECT before_class,after_class FROM MEMBER_ADMIN_AUDIT LIMIT 0");
            if (lifecycle.isWithdrawalEnabled() && !cleanup.enabled())
                throw new IllegalStateException("Withdrawal intake requires cleanup");
            if (!Integer.valueOf(1).equals(database.queryForObject(
                    "SELECT id FROM MEMBER_BENEFIT_GUARD WHERE id=1", Integer.class)))
                throw new IllegalStateException("Member benefit guard missing");
            if (!benefits.ready()) throw new IllegalStateException("Member benefit key policy is incompatible");
            if (!Integer.valueOf(1).equals(database.queryForObject(
                    "SELECT id FROM MEMBER_LIFECYCLE_GUARD WHERE id=1", Integer.class)))
                throw new IllegalStateException("Member lifecycle guard missing");
            String creditContract = "auth-next-05:v22:" + com.sakezuki.backend.credit.CreditTransactions.SERVICE_ZONE
                    + ":" + credits.getOnboardingGrant() + ":" + credits.getOnboardingValidity().getSeconds()
                    + ":" + credits.getOnboardingDailyLimit() + ":" + credits.getInitialGrant();
            var contracts = new java.util.HashMap<>(Map.of("status", "UP", "signupPolicy", signupPolicy.contract(),
                    "oauthProviderContract", "auth-next-03:" + naver.contract(),
                    "memberIdentityContract", "auth-next-03a:v20",
                    "onboardingContract", "auth-next-04:v21:" + examples.contract(), "creditContract", creditContract,
                    "verificationContract", turnstile.contract(), "accountSecurityContract", accountSecurity.contract(),
                    "sessionManagementContract", "auth-next-08:v25:family-required",
                    "memberLifecycleContract", "auth-next-10b:v26:" + lifecycle.isWithdrawalEnabled() + ":" + lifecycle.isAdminEnabled()));
            contracts.put("memberCleanupContract", cleanup.contract());
            contracts.put("ugcImageReviewContract",reviewImages.contract());
            contracts.put("recommendationContract",recommendation.contract());
            return ResponseEntity.ok().header("Cache-Control", "no-store").body(contracts);
        } catch (RuntimeException error) {
            return ResponseEntity.status(503).header("Cache-Control", "no-store").body(Map.of("status", "DOWN"));
        }
    }
}
