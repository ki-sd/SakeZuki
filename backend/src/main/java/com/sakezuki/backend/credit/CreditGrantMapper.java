package com.sakezuki.backend.credit;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
interface CreditGrantMapper {
    record Grant(long id, String source, long remaining, Long expiresAtEpoch, boolean dailyLimited, boolean expiredUnused) {}
    record Usage(int dailyLimit, int used) {}
    record Expiry(Long memberNo, long id, long expiresAtEpoch) {}

    @Insert("INSERT INTO CREDIT_RECONCILIATION(member_no,baseline_balance,baseline_ledger_id) VALUES(#{member},0,0)")
    void createCheckpoint(Long member);

    @Select("""
            SELECT c.baseline_balance + COALESCE(
                (SELECT SUM(l.delta) FROM CREDIT_LEDGER l WHERE l.member_no=c.member_no AND l.id>c.baseline_ledger_id),0)
            FROM CREDIT_RECONCILIATION c WHERE c.member_no=#{member}
            """)
    Long ledgerBalance(Long member);

    @Select("""
            SELECT g.id,g.source,g.remaining,g.expires_at_epoch,g.daily_limited,
                EXISTS(SELECT 1 FROM CREDIT_LEDGER l WHERE l.member_no=g.member_no
                    AND l.credit_grant_id=g.id AND l.kind='EXPIRE' AND l.delta<0) AS expiredUnused
            FROM CREDIT_GRANT g WHERE g.member_no=#{member}
            ORDER BY g.expires_at_epoch IS NULL, g.expires_at_epoch,g.id
            """)
    List<Grant> grants(Long member);

    @Insert("""
            INSERT INTO CREDIT_GRANT(member_no,source,policy_version,reference_id,issued_amount,remaining,
                issued_at_epoch,expires_at_epoch,daily_limited)
            VALUES(#{member},#{source},#{policy},'INITIAL',#{amount},#{amount},#{now},#{expires},#{limited})
            """)
    void initial(@Param("member") Long member, @Param("source") String source, @Param("policy") String policy,
                 @Param("amount") long amount, @Param("now") long now, @Param("expires") Long expires,
                 @Param("limited") boolean limited);

    @Select("SELECT id FROM CREDIT_GRANT WHERE member_no=#{member} AND source=#{source} AND reference_id='INITIAL'")
    long initialId(@Param("member") Long member, @Param("source") String source);

    @Update("UPDATE CREDIT_GRANT SET remaining=remaining+#{delta} WHERE member_no=#{member} AND id=#{id}")
    int change(@Param("member") Long member, @Param("id") long id, @Param("delta") long delta);

    @Select("SELECT daily_limit,used FROM CREDIT_DAILY_USAGE WHERE member_no=#{member} AND service_date=#{date}")
    Usage usage(@Param("member") Long member, @Param("date") LocalDate date);

    @Insert("INSERT INTO CREDIT_DAILY_USAGE(member_no,service_date,daily_limit,used) VALUES(#{member},#{date},#{limit},1)")
    int beginUsage(@Param("member") Long member, @Param("date") LocalDate date, @Param("limit") int limit);

    @Update("""
            UPDATE CREDIT_DAILY_USAGE SET used=used+#{delta} WHERE member_no=#{member}
                AND service_date=#{date} AND used+#{delta} BETWEEN 0 AND daily_limit
            """)
    int changeUsage(@Param("member") Long member, @Param("date") LocalDate date, @Param("delta") int delta);

    @Select("""
            SELECT member_no,id,expires_at_epoch FROM CREDIT_GRANT
            WHERE expires_at_epoch<=#{now} AND remaining>0
                AND (expires_at_epoch>#{afterEpoch} OR (expires_at_epoch=#{afterEpoch} AND id>#{afterId}))
            ORDER BY expires_at_epoch,id LIMIT 100
            """)
    List<Expiry> due(@Param("now") long now, @Param("afterEpoch") long afterEpoch, @Param("afterId") long afterId);
}
