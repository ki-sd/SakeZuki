package com.sakezuki.backend.credit;

import org.apache.ibatis.annotations.*;
import java.util.List;
import java.time.LocalDate;

@Mapper
public interface CreditMapper {
    record Request(String id, Long memberNo, String idempotencyKey, String payloadHash, String kind,
                   String inputValue, String status, String resultSnapshot, long createdAtEpoch,
                   Long completedAtEpoch, Long expiresAtEpoch, Long creditGrantId, LocalDate creditServiceDate,
                   String debitCategory, Integer debitCost) {}
    record History(String id, String kind, String inputValue, long completedAtEpoch, long expiresAtEpoch, String inputLabel) {}
    String HISTORY_COLUMNS = "r.id,r.kind,r.input_value,r.completed_at_epoch,r.expires_at_epoch," +
            "CASE WHEN r.kind='SAKE' THEN r.input_value ELSE COALESCE(" +
            "NULLIF(JSON_UNQUOTE(JSON_EXTRACT(r.result_snapshot,'$.sake.nameKo')),'null')," +
            "NULLIF(JSON_UNQUOTE(JSON_EXTRACT(r.result_snapshot,'$.sake.nameJa')),'null')," +
            "CONCAT('사케 #',r.input_value)) END AS input_label ";
    record Entry(long id, String referenceId, String kind, long delta, long balanceAfter, long createdAtEpoch,
                 Long creditGrantId, LocalDate creditServiceDate) {}

    @Select("SELECT status FROM MEMBER WHERE no=#{member} FOR UPDATE")
    String lockMember(Long member);
    @Select("""
            SELECT EXISTS(SELECT 1 FROM MEMBER WHERE no=#{member} AND status='ACTIVE'
                AND demo_expires_at_epoch IS NULL AND SHA2(lifecycle_id,256)=#{hash})
            """)
    boolean operatorAccount(@Param("member") Long member, @Param("hash") String hash);

    @Select("SELECT EXISTS(SELECT 1 FROM CREDIT_LEDGER WHERE member_no=#{member} AND reference_id=#{id} AND kind='RESERVE')")
    boolean hasDebit(@Param("member") Long member, @Param("id") String id);

    @Select("SELECT onboarding_signup FROM MEMBER WHERE no=#{member}")
    boolean onboardingSignup(Long member);
    @Select("""
            SELECT EXISTS(SELECT 1 FROM MEMBER_ONBOARDING o JOIN MEMBER m ON m.no=o.member_no
                WHERE o.member_no=#{member} AND o.stage='COMPLETE' AND o.onboarding_completed_epoch IS NOT NULL
                  AND (m.initial_benefit_limited OR EXISTS(SELECT 1 FROM CREDIT_LEDGER l
                    JOIN CREDIT_GRANT g ON g.member_no=l.member_no AND g.id=l.credit_grant_id
                        AND g.source='ONBOARDING_FREE' AND g.reference_id='INITIAL' AND g.issued_amount=l.delta
                    WHERE l.member_no=m.no AND l.reference_id='INITIAL' AND l.kind='GRANT' AND l.delta>0)))
            """)
    boolean onboardingCreditComplete(Long member);
    @Select("""
            SELECT completion_attempt_id FROM MEMBER_ONBOARDING
            WHERE member_no=#{member} AND stage='COMPLETE' AND completion_progress_version=#{version}
            """)
    String completedAttempt(@Param("member") Long member, @Param("version") long version);

    @Update("""
            UPDATE MEMBER_ONBOARDING SET stage='COMPLETE',onboarding_completed_epoch=#{now},
                completion_attempt_id=#{attempt},completion_progress_version=#{version},version=version+1
            WHERE member_no=#{member} AND stage='VERIFICATION_PENDING' AND version=#{version}
            """)
    int markOnboardingComplete(@Param("member") Long member, @Param("version") long version,
                               @Param("attempt") String attempt, @Param("now") long now);
    @Select("SELECT demo_expires_at_epoch FROM MEMBER WHERE no=#{member}")
    Long demoExpiry(Long member);
    @Select("SELECT EXISTS(SELECT 1 FROM CREDIT_LEDGER WHERE member_no=#{member} AND reference_id='INITIAL' AND kind='GRANT')")
    boolean hasInitialGrant(Long member);
    @Select("SELECT EXISTS(SELECT 1 FROM MEMBER WHERE no=#{member} AND initial_benefit_limited)")
    boolean initialBenefitLimited(Long member);
    @Update("UPDATE MEMBER SET initial_benefit_limited=TRUE WHERE no=#{member}")
    int limitInitialBenefit(Long member);
    @Select("SELECT EXISTS(SELECT 1 FROM RECOMMEND_REQUEST WHERE member_no=#{member} AND status='RESERVED')")
    boolean outstanding(Long member);
    @Select("SELECT COUNT(*) FROM MEMBER_VERIFICATION WHERE member_no=#{member} AND verified_at_epoch IS NOT NULL AND adult=TRUE")
    boolean verified(Long member);
    @Select("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=#{member} FOR UPDATE")
    Long lockBalance(Long member);
    @Select("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=#{member}")
    Long balance(Long member);
    @Insert("INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES(#{member},#{amount})")
    void createAccount(@Param("member") Long member, @Param("amount") long amount);
    @Update("UPDATE CREDIT_ACCOUNT SET balance=balance+#{delta} WHERE member_no=#{member} AND balance+#{delta}>=0")
    int change(@Param("member") Long member, @Param("delta") long delta);
    @Select("SELECT * FROM RECOMMEND_REQUEST WHERE member_no=#{member} AND idempotency_key=#{key}")
    Request byKey(@Param("member") Long member, @Param("key") String key);
    @Select("SELECT * FROM RECOMMEND_REQUEST WHERE member_no=#{member} AND id=#{id} FOR UPDATE")
    Request lockRequest(@Param("member") Long member, @Param("id") String id);
    @Select("SELECT * FROM RECOMMEND_REQUEST WHERE member_no=#{member} AND id=#{id}")
    Request byId(@Param("member") Long member, @Param("id") String id);
    @Insert("INSERT INTO RECOMMEND_REQUEST(id,member_no,idempotency_key,payload_hash,kind,input_value,status,created_at_epoch,credit_grant_id,credit_service_date,debit_category,debit_cost) " +
            "VALUES(#{id},#{memberNo},#{idempotencyKey},#{payloadHash},#{kind},#{inputValue},'RESERVED',#{createdAtEpoch}," +
            "#{creditGrantId},#{creditServiceDate},#{debitCategory},#{debitCost})")
    void reserve(Request request);
    @Update("UPDATE RECOMMEND_REQUEST SET status='COMPLETED',result_snapshot=#{json},completed_at_epoch=#{now},expires_at_epoch=#{expires} WHERE id=#{id} AND status='RESERVED'")
    int complete(@Param("id") String id, @Param("json") String json, @Param("now") long now, @Param("expires") long expires);
    @Update("UPDATE RECOMMEND_REQUEST SET status=#{status},input_value=NULL WHERE id=#{id} AND status='RESERVED'")
    int fail(@Param("id") String id, @Param("status") String status);
    @Insert("INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch,credit_grant_id,credit_service_date) " +
            "VALUES(#{member},#{reference},#{kind},#{delta},#{balance},#{now},#{grant},#{date})")
    void ledger(@Param("member") Long member, @Param("reference") String reference, @Param("kind") String kind,
                @Param("delta") long delta, @Param("balance") long balance, @Param("now") long now,
                @Param("grant") Long grant, @Param("date") LocalDate date);
    @Select("SELECT " + HISTORY_COLUMNS + "FROM RECOMMEND_REQUEST r LEFT JOIN CREDIT_LEDGER l ON l.member_no=r.member_no AND l.reference_id=r.id AND l.kind='COMMIT' " +
            "WHERE r.member_no=#{member} AND r.status='COMPLETED' AND r.expires_at_epoch>#{now} AND r.result_snapshot IS NOT NULL " +
            "ORDER BY r.completed_at_epoch DESC,l.id DESC,r.id DESC LIMIT 30 OFFSET #{offset}")
    List<History> history(@Param("member") Long member, @Param("now") long now, @Param("offset") int offset);
    // 개인 기록에서만 찾는다. 공용 캐시 적중은 무료 열람 권리를 의미하지 않는다.
    @Select("SELECT " + HISTORY_COLUMNS + "FROM RECOMMEND_REQUEST r LEFT JOIN CREDIT_LEDGER l ON l.member_no=r.member_no AND l.reference_id=r.id AND l.kind='COMMIT' " +
            "WHERE r.member_no=#{member} AND r.payload_hash=#{hash} AND r.status='COMPLETED' " +
            "AND r.expires_at_epoch>#{now} AND r.result_snapshot IS NOT NULL " +
            "ORDER BY r.completed_at_epoch DESC,l.id DESC,r.id DESC LIMIT 1")
    History latestMatching(@Param("member") Long member, @Param("hash") String hash, @Param("now") long now);
    @Select("SELECT id,reference_id,kind,delta,balance_after,created_at_epoch,credit_grant_id,credit_service_date FROM CREDIT_LEDGER WHERE member_no=#{member} ORDER BY id DESC LIMIT 50 OFFSET #{offset}")
    List<Entry> entries(@Param("member") Long member, @Param("offset") int offset);
    @Select("SELECT * FROM RECOMMEND_REQUEST WHERE status='RESERVED' AND created_at_epoch<#{before} ORDER BY created_at_epoch LIMIT 100")
    List<Request> stale(long before);
    @Update("UPDATE RECOMMEND_REQUEST SET result_snapshot=NULL,input_value=NULL WHERE status='COMPLETED' AND expires_at_epoch<=#{now} AND result_snapshot IS NOT NULL LIMIT 100")
    int eraseExpired(long now);
    @Delete("DELETE FROM IDENTITY_CHALLENGE WHERE expires_at_epoch<#{now} LIMIT 100")
    int eraseChallenges(long now);
}
