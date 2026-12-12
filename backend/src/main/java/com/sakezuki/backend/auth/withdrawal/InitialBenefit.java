package com.sakezuki.backend.auth.withdrawal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class InitialBenefit {
    private final JdbcTemplate db;
    private final WithdrawalPolicy policy;
    private final Clock clock;
    private final Map<String, SecretKeySpec> keys = new TreeMap<>();

    InitialBenefit(JdbcTemplate db, WithdrawalPolicy policy, Clock clock) {
        this.db = db;
        this.policy = policy;
        this.clock = clock;
        if (policy.benefitEnabled()) {
            for (var entry : policy.keys().entrySet()) {
                byte[] key = Base64.getDecoder().decode(entry.getValue());
                if (key.length < 32) throw new IllegalArgumentException("Benefit key must contain at least 256 bits");
                keys.put(entry.getKey(), new SecretKeySpec(key, "HmacSHA256"));
            }
            if (!keys.containsKey(policy.currentKey())) throw new IllegalArgumentException("Current benefit key is missing");
        }
    }

    record Identity(String provider, String subject) {}

    private List<Identity> identities(long member) {
        return db.query("""
                SELECT provider,provider_user_id FROM SOCIAL_ACCOUNT
                WHERE member_no=? AND provider IN ('GOOGLE','NAVER') ORDER BY provider,provider_user_id
                """, (row, i) -> new Identity(row.getString(1), row.getString(2)), member);
    }

    // 모든 호출자는 먼저 MEMBER를 잠근다. 혜택 판정과 원장 기록 사이에 연결 변경을 끼워 넣지 못한다.
    public boolean claim(long member, boolean positiveGrant) {
        if (!policy.benefitEnabled() || !positiveGrant) return true;
        lock();
        var identities = identities(member);
        for (var id : identities) {
            for (var version : keys.keySet()) if (exists(id, version)) return false;
        }
        for (var id : identities) bind(member, id);
        return true;
    }

    public void linked(long member, String provider, String subject) {
        if (!policy.benefitEnabled() || !paid(member)) return;
        lock();
        bind(member, new Identity(provider, subject));
    }

    public void unlinking(long member, String provider, String subject) {
        if (!policy.benefitEnabled() || !paid(member)) return;
        lock();
        // 연결을 끊어도 지급을 받은 회원의 탈퇴까지 연계 근거를 유지한다.
        bind(member, new Identity(provider, subject));
    }

    public void withdrawing(long member, long benefitUntil) {
        mutex();
        if (policy.benefitEnabled()) {
            if (!ready()) throw new IllegalStateException("Required benefit key version missing");
            if (paid(member)) for (var identity : identities(member)) bind(member, identity);
        }
        db.update("""
                UPDATE SOCIAL_INITIAL_BENEFIT b JOIN MEMBER m ON m.lifecycle_id=b.member_lifecycle_id
                SET b.expires_epoch=? WHERE m.no=? AND b.expires_epoch IS NULL
                """, benefitUntil, member);
    }

    public boolean ready() {
        if (!policy.benefitEnabled()) return true;
        if (!keys.keySet().containsAll(db.queryForList("""
                SELECT DISTINCT key_version FROM SOCIAL_INITIAL_BENEFIT
                WHERE expires_epoch IS NULL OR expires_epoch>?
                """, String.class, clock.instant().getEpochSecond()))) return false;
        return db.query("SELECT key_version,verifier FROM MEMBER_BENEFIT_KEY", (row, i) -> {
            String version = row.getString(1);
            return !keys.containsKey(version) || java.security.MessageDigest.isEqual(row.getBytes(2), verifier(version));
        }).stream().allMatch(Boolean::booleanValue);
    }

    void expire(long now) {
        db.update("DELETE FROM SOCIAL_INITIAL_BENEFIT WHERE expires_epoch<=? LIMIT 200", now);
    }

    private void lock() {
        mutex();
        if (!ready()) throw new IllegalStateException("Required benefit key version missing");
        for (String version : keys.keySet()) {
            db.update("""
                    INSERT INTO MEMBER_BENEFIT_KEY(key_version,verifier) VALUES(?,?)
                    ON DUPLICATE KEY UPDATE key_version=MEMBER_BENEFIT_KEY.key_version
                    """, version, verifier(version));
            byte[] stored = db.queryForObject("SELECT verifier FROM MEMBER_BENEFIT_KEY WHERE key_version=? FOR UPDATE",
                    byte[].class, version);
            if (!java.security.MessageDigest.isEqual(stored, verifier(version)))
                throw new IllegalStateException("Benefit key does not match its registered version");
        }
    }

    private void mutex() {
        db.queryForObject("SELECT id FROM MEMBER_BENEFIT_GUARD WHERE id=1 FOR UPDATE", Integer.class);
    }

    private boolean paid(long member) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM CREDIT_LEDGER WHERE member_no=? AND reference_id='INITIAL' AND kind='GRANT' AND delta>0)
                """, Boolean.class, member));
    }

    private boolean exists(Identity id, String version) {
        return !db.queryForList("""
                SELECT 1 FROM SOCIAL_INITIAL_BENEFIT WHERE provider=? AND key_version=? AND digest=?
                    AND (expires_epoch IS NULL OR expires_epoch>?) LIMIT 1 FOR UPDATE
                """, Integer.class, id.provider, version, digest(id, version), clock.instant().getEpochSecond()).isEmpty();
    }

    private void bind(long member, Identity id) {
        String version = policy.currentKey();
        byte[] hash = digest(id, version);
        // 같은 소셜 식별자라도 지급받은 회원별로 근거를 남긴다. 재처리로 확정된 만료를 되돌리지 않는다.
        db.update("""
                INSERT INTO SOCIAL_INITIAL_BENEFIT(provider,key_version,digest,member_lifecycle_id,policy_version)
                SELECT ?,?,?,m.lifecycle_id,? FROM MEMBER m WHERE m.no=?
                ON DUPLICATE KEY UPDATE expires_epoch=SOCIAL_INITIAL_BENEFIT.expires_epoch
                """, id.provider, version, hash, policy.version(), member);
    }

    private byte[] digest(Identity id, String version) {
        var hmac = mac(version);
        hmac.update("sakezuki:initial-benefit:v1".getBytes(StandardCharsets.US_ASCII));
        // 길이를 붙여 제공자와 외부 식별자의 경계를 고정한다.
        for (String part : List.of(id.provider, id.subject)) {
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            hmac.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            hmac.update(bytes);
        }
        return hmac.doFinal();
    }

    private byte[] verifier(String version) {
        return mac(version).doFinal("sakezuki:benefit-key-verifier:v1".getBytes(StandardCharsets.US_ASCII));
    }

    private Mac mac(String version) {
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(keys.get(version));
            return hmac;
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException("Benefit digest unavailable", error);
        }
    }
}
