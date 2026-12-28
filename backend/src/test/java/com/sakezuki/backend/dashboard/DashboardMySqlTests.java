package com.sakezuki.backend.dashboard;

import com.sakezuki.backend.ugc.AdminReviewAccess;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.google.genai.api-key=test",
        "spring.security.oauth2.client.registration.google.client-id=test",
        "spring.security.oauth2.client.registration.google.client-secret=test",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "spring.datasource.url=${AUTH_TEST_JDBC_URL}", "spring.datasource.username=${AUTH_TEST_DB_USER}",
        "spring.datasource.password=${AUTH_TEST_DB_PASSWORD}"})
@Transactional
class DashboardMySqlTests {
    @Autowired JdbcTemplate db;
    @Autowired DashboardMapper mapper;
    @Autowired org.mybatis.spring.SqlSessionTemplate session;
    @Autowired AdminReviewAccess access;

    @Test
    void kstWindowsAndRetainedRowsDoNotMultiplyCharges() {
        var instant = Instant.parse("2035-03-31T15:00:00Z");
        long now = instant.getEpochSecond();
        var service = new DashboardService(access, mapper, Clock.fixed(instant, ZoneOffset.UTC));
        long admin = insertMember(now - 30 * 86400, "ACTIVE");
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_ADMIN')", admin);
        var before = service.read(admin);
        assertEquals(new DashboardService.Period(0,0,0), before.requests());
        assertEquals(30, before.days().size());
        long user = insertMember(now, "ACTIVE");
        db.update("UPDATE MEMBER SET account_class='GENERAL' WHERE no=?", user);
        db.update("UPDATE MEMBER SET account_class='OPERATIONS' WHERE no=?", admin);
        insertMember(now - 1, "SUSPENDED");
        insertMember(now - 6 * 86400, "WITHDRAWN");
        insertMember(now - 6 * 86400 - 1, "ACTIVE");
        insertMember(now - 29 * 86400, "ACTIVE");
        insertMember(now - 29 * 86400 - 1, "ACTIVE");
        db.update("INSERT INTO MEMBER_ONBOARDING(member_no,stage) VALUES(?,'COMPLETE')", user);
        for (var status : new String[]{"PENDING","NEEDS_REVISION","APPROVED","REJECTED","CANCELLED"}) {
            db.update("""
                    INSERT INTO CATALOG_SUBMISSION(id,owner_no,status,creation_key,payload_hash)
                    VALUES(UUID(),?,?,UUID(),REPEAT('0',64))
                    """, user, status);
        }
        request(admin, now, "COMPLETED");
        String paid = request(user, now - 1, "COMPLETED");
        String failed = request(user, now - 6 * 86400, "FAILED");
        request(user, now - 29 * 86400, "TIMED_OUT");
        request(user, now - 29 * 86400 - 1, "COMPLETED");
        db.update("INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES(?,7)", user);
        db.update("""
                INSERT INTO CREDIT_GRANT(member_no,source,policy_version,reference_id,issued_amount,
                    remaining,issued_at_epoch,expires_at_epoch,daily_limited)
                VALUES(?,'LEGACY','test','one',8,5,0,NULL,FALSE),(?,'ONBOARDING_FREE','test','two',2,2,0,?,TRUE)
                """,user,user,now);
        ledger(user,"one","GRANT",8,8);
        ledger(user,"two","GRANT",2,10);
        ledger(user,paid,"RESERVE",-1,9);
        ledger(user,paid,"COMMIT",0,9);
        ledger(user,failed,"RESERVE",-1,8);
        ledger(user,failed,"REFUND",1,9);
        ledger(user,"expired","EXPIRE",-2,7);

        // JDBC로 추가한 픽스처는 같은 트랜잭션의 MyBatis 1차 캐시를 무효화하지 않는다.
        session.clearCache();
        var report = service.read(admin);
        assertEquals(new DashboardService.Period(1,3,5), report.signups());
        assertEquals(new DashboardService.Period(1,3,4), report.requests());
        assertEquals(2, report.completed30());
        assertEquals(2, report.failed30());
        assertEquals(new DashboardService.Period(1,1,1), report.service().signups());
        assertEquals(new DashboardService.Period(0,2,3), report.service().requests());
        assertEquals(new DashboardService.Period(1,1,1), report.internalRequests());
        assertEquals(1, report.service().credits().spent());
        db.update("UPDATE MEMBER SET account_class='TEST' WHERE no=?", user);
        session.clearCache();
        var reclassified = service.read(admin);
        assertEquals(new DashboardService.Period(0,0,0), reclassified.service().requests());
        assertEquals(report.requests(), reclassified.requests());
        db.update("UPDATE MEMBER SET account_class='GENERAL' WHERE no=?", user);
        assertEquals("2035-04-01", report.days().getLast().date().toString());
        var m = before.members();
        assertEquals(new DashboardMapper.Members(m.total()+6,m.active()+4,m.onboarded()+1), report.members());
        var c = before.credits();
        assertEquals(new DashboardMapper.Credits(c.issued()+10,c.spent()+1,c.expired()+2,c.valid()+5), report.credits());
        var r = before.reviews();
        assertEquals(new DashboardMapper.Reviews(r.pending()+1,r.revision()+1,r.approved()+1,r.rejected()+1), report.reviews());
        assertEquals(report.catalog().total(), report.catalog().withImage()+report.catalog().withoutImage());
        session.clearCache();
        assertEquals(report, service.read(admin));
        assertEquals(7L, db.queryForObject("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=?", Long.class,user));
    }

    private long insertMember(long epoch, String status) {
        String name = UUID.randomUUID().toString();
        db.update("INSERT INTO MEMBER(name,status,created_at) VALUES(?,?,FROM_UNIXTIME(?))", name,status,epoch);
        return db.queryForObject("SELECT no FROM MEMBER WHERE name=?", Long.class,name);
    }

    private String request(long member, long epoch, String status) {
        String id = UUID.randomUUID().toString();
        db.update("""
                INSERT INTO RECOMMEND_REQUEST(id,member_no,idempotency_key,payload_hash,kind,status,created_at_epoch)
                VALUES(?,?,UUID(),REPEAT('0',64),'SAKE',?,?)
                """,id,member,status,epoch);
        return id;
    }

    private void ledger(long member, String reference, String kind, int delta, int balance) {
        db.update("""
                INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
                VALUES(?,?,?,?,?,0)
                """,member,reference,kind,delta,balance);
    }
}
