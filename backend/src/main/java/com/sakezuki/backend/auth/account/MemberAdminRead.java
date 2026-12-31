package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.credit.CreditSummary;
import com.sakezuki.backend.credit.CreditTransactions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class MemberAdminRead {
    private static final int SIZE = 20;
    private final MemberLifecycle lifecycle;
    private final JdbcClient db;
    private final CreditTransactions credits;
    private final Clock clock;
    private final ObjectMapper json;

    record Page<T>(List<T> items, Integer next) {}
    record Profile(List<String> roles, boolean initialGranted, boolean initialLimited, Long lastRetainedSessionAt) {}
    record Preferences(String stage, Long completedAt, String taste, String purpose, boolean personalization) {}
    record CreditTotals(long issued, long spent, long reserved, long refunded, long expired) {}
    record Ledger(long id, long at, String kind, long delta, long balanceAfter, String reference, String source,
                  LocalDate serviceDate, Integer amount) {}
    record CreditView(CreditSummary current, boolean operatorExempt, CreditTotals totals, Page<Ledger> ledger) {}
    record Usage(long total, long completed, long failed, long reserved, long spent, Long lastAt) {}
    record Pairing(String id, String kind, String status, String input, long createdAt, Long expiresAt,
                   Integer resultCount, Boolean personalized, Integer charged, Integer reserved, boolean refunded,
                   boolean snapshotAvailable) {}
    record Result(Long sakeNo, boolean catalogExists, String nameKo, String nameJa, String brewery, String reason) {}
    record PairingDetail(Pairing request, List<Result> results, Result selectedSake) {}
    record PairingPage(Usage usage, Page<Pairing> requests) {}
    record Submission(String id, String status, String nameKo, String nameJa, String brewery, String attachment,
                      LocalDateTime createdAt, LocalDateTime updatedAt, LocalDateTime reviewedAt, Long reviewer,
                      String reason, Long sakeNo) {}
    record SubmissionTotals(long total, long pending, long revision, long approved, long rejected, long cancelled) {}
    record Submissions(SubmissionTotals totals, Page<Submission> requests) {}
    record Audit(long id, Long actor, long at, String operation, String reason, String beforeStatus, String afterStatus,
                 String beforeClass, String afterClass, int revokedCount) {}
    enum SubmissionStatus { PENDING, NEEDS_REVISION, APPROVED, REJECTED, CANCELLED }

    public Profile profile(Jwt jwt, long member) {
        String status = authorize(jwt, member);
        if ("WITHDRAWN".equals(status)) return new Profile(List.of(), false, false, null);
        var roles = db.sql("SELECT authority FROM MEMBER_AUTHORITY WHERE member_no=:member ORDER BY authority")
                .param("member", member).query(String.class).list();
        return db.sql("""
                SELECT EXISTS(SELECT 1 FROM CREDIT_LEDGER WHERE member_no=m.no AND kind='GRANT'
                    AND reference_id='INITIAL' AND delta>0) granted, m.initial_benefit_limited,
                    (SELECT MAX(created_at_epoch) FROM AUTH_TOKEN_FAMILY WHERE member_no=m.no) session_at
                FROM MEMBER m WHERE m.no=:member
                """).param("member", member).query((rs, i) -> new Profile(roles, rs.getBoolean(1), rs.getBoolean(2),
                rs.getObject(3, Long.class))).single();
    }

    public Preferences preferences(Jwt jwt, long member) {
        activeData(jwt, member);
        return db.sql("""
                SELECT stage, onboarding_completed_epoch AS completedAt, taste, purpose, personalization
                FROM MEMBER_ONBOARDING WHERE member_no=:member
                """).param("member", member).query(Preferences.class).optional().orElse(null);
    }

    // COMMIT 원장의 delta는 0이다. 같은 회원과 요청의 예약 수량으로 확정 사용량을 계산한다.
    private static final String RESERVATION_JOIN = """
            LEFT JOIN CREDIT_LEDGER r ON r.member_no=l.member_no AND r.reference_id=l.reference_id
                AND r.kind='RESERVE' AND l.kind='COMMIT'
            """;

    public CreditView credit(Jwt jwt, long member, int page) {
        activeData(jwt, member);
        var totals = db.sql("""
                SELECT COALESCE(SUM(IF(l.kind='GRANT',l.delta,0)),0) issued,
                       COALESCE(SUM(IF(l.kind='COMMIT',-r.delta,0)),0) spent,
                       COALESCE(SUM(IF(l.kind='RESERVE' AND q.status='RESERVED',-l.delta,0)),0) reserved,
                       COALESCE(SUM(IF(l.kind='REFUND',l.delta,0)),0) refunded,
                       COALESCE(SUM(IF(l.kind IN ('EXPIRE','WITHDRAW_EXPIRE'),-l.delta,0)),0) expired
                FROM CREDIT_LEDGER l
                """ + RESERVATION_JOIN + """
                LEFT JOIN RECOMMEND_REQUEST q ON q.member_no=l.member_no AND q.id=l.reference_id AND l.kind='RESERVE'
                WHERE l.member_no=:member
                """).param("member", member).query(CreditTotals.class).single();
        var entries = db.sql("""
                SELECT l.id,l.created_at_epoch AS `at`,l.kind,l.delta,l.balance_after balanceAfter,l.reference_id reference,
                       g.source,l.credit_service_date serviceDate,IF(l.kind='COMMIT',-r.delta,ABS(l.delta)) amount
                FROM CREDIT_LEDGER l
                """ + RESERVATION_JOIN + """
                LEFT JOIN CREDIT_GRANT g ON g.member_no=l.member_no AND g.id=l.credit_grant_id
                WHERE l.member_no=:member ORDER BY l.id DESC LIMIT 21 OFFSET :offset
                """).param("member", member).param("offset", offset(page)).query(Ledger.class).list();
        return new CreditView(credits.summary(member), credits.operatorAccount(member), totals, page(entries, page));
    }

    static final String SNAPSHOT = """
            q.status='COMPLETED' AND q.expires_at_epoch>:now AND JSON_VALID(q.result_snapshot)
            """;
    private static final String PAIRING = """
            SELECT q.id,q.kind,q.status,IF(q.status='COMPLETED' AND NOT COALESCE((%1$s),FALSE),NULL,q.input_value) input,q.created_at_epoch createdAt,q.expires_at_epoch expiresAt,
                IF(%1$s,JSON_LENGTH(JSON_EXTRACT(q.result_snapshot,IF(q.kind='SAKE','$.recommendations','$.recommends'))),NULL) resultCount,
                IF(%1$s, CASE JSON_UNQUOTE(JSON_EXTRACT(q.result_snapshot,'$.personalized'))
                    WHEN 'true' THEN TRUE WHEN 'false' THEN FALSE ELSE NULL END,NULL) personalized,
                IF(c.id IS NOT NULL AND r.id IS NOT NULL AND f.id IS NULL,-r.delta,
                   IF(q.status='COMPLETED' AND r.id IS NULL AND q.credit_grant_id IS NULL AND q.debit_cost IS NULL,0,NULL)) charged,
                IF(q.status='RESERVED',-r.delta,NULL) reserved, f.id IS NOT NULL refunded,
                COALESCE((%1$s),FALSE) snapshotAvailable
            FROM RECOMMEND_REQUEST q
            LEFT JOIN CREDIT_LEDGER r ON r.member_no=q.member_no AND r.reference_id=q.id AND r.kind='RESERVE'
            LEFT JOIN CREDIT_LEDGER c ON c.member_no=q.member_no AND c.reference_id=q.id AND c.kind='COMMIT'
            LEFT JOIN CREDIT_LEDGER f ON f.member_no=q.member_no AND f.reference_id=q.id AND f.kind='REFUND'
            """.formatted(SNAPSHOT);

    public PairingPage pairings(Jwt jwt, long member, int page) {
        activeData(jwt, member);
        var totals = db.sql("""
                SELECT COUNT(*) total, COUNT(IF(q.status='COMPLETED',1,NULL)) completed,
                    COUNT(IF(q.status IN ('FAILED','TIMED_OUT'),1,NULL)) failed,
                    COUNT(IF(q.status='RESERVED',1,NULL)) reserved,
                    COALESCE(SUM(IF(c.id IS NOT NULL,-r.delta,0)),0) spent, MAX(q.created_at_epoch) lastAt
                FROM RECOMMEND_REQUEST q
                LEFT JOIN CREDIT_LEDGER r ON r.member_no=q.member_no AND r.reference_id=q.id AND r.kind='RESERVE'
                LEFT JOIN CREDIT_LEDGER c ON c.member_no=q.member_no AND c.reference_id=q.id AND c.kind='COMMIT'
                WHERE q.member_no=:member
                """).param("member", member).query(Usage.class).single();
        var rows = db.sql(PAIRING + " WHERE q.member_no=:member ORDER BY q.created_at_epoch DESC,q.id DESC LIMIT 21 OFFSET :offset")
                .param("member", member).param("now", now()).param("offset", offset(page)).query(Pairing.class).list();
        return new PairingPage(totals, page(rows, page));
    }

    public PairingDetail pairing(Jwt jwt, long member, UUID id) {
        activeData(jwt, member);
        long time = now();
        var request = db.sql(PAIRING + " WHERE q.member_no=:member AND q.id=:id")
                .param("member", member).param("id", id.toString()).param("now", time).query(Pairing.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원의 페어링 요청을 찾을 수 없습니다."));
        if (!request.snapshotAvailable()) return new PairingDetail(request, List.of(), null);
        String snapshot = db.sql("SELECT q.result_snapshot FROM RECOMMEND_REQUEST q WHERE q.member_no=:member AND q.id=:id AND " + SNAPSHOT)
                .param("member", member).param("id", id.toString()).param("now", time).query(String.class).single();
        JsonNode saved = json.readTree(snapshot);
        JsonNode items = saved.path("SAKE".equals(request.kind()) ? "recommendations" : "recommends");
        JsonNode selected = saved.path("sake");
        var numbers = new ArrayList<Long>();
        items.forEach(item -> { if (item.path("no").isIntegralNumber() && "SAKE".equals(request.kind())) numbers.add(item.path("no").longValue()); });
        if (selected.path("no").isIntegralNumber()) numbers.add(selected.path("no").longValue());
        var existing = numbers.isEmpty() ? List.<Long>of() : db.sql("SELECT no FROM SAKE WHERE no IN (:numbers)")
                .param("numbers", numbers).query(Long.class).list();
        var results = new ArrayList<Result>();
        items.forEach(item -> results.add(result(item, "SAKE".equals(request.kind()), existing)));
        return new PairingDetail(request, results, selected.isObject() ? result(selected, true, existing) : null);
    }

    private static Result result(JsonNode item, boolean sake, List<Long> existing) {
        Long no = sake && item.path("no").isIntegralNumber() ? item.path("no").longValue() : null;
        String name = item.path("nameKo").asString(null);
        if (!sake && name == null) name = item.path("name").asString(null);
        return new Result(no, no != null && existing.contains(no), name, item.path("nameJa").asString(null),
                item.path("breweryNameKo").asString(null), item.path("reason").asString(null));
    }

    public Submissions submissions(Jwt jwt, long member, int page, SubmissionStatus status, LocalDate from, LocalDate through) {
        activeData(jwt, member);
        if (from != null && through != null && from.isAfter(through))
            throw new IllegalArgumentException("제보 기간을 확인해 주세요.");
        var totals = db.sql("""
                SELECT COUNT(*) total,COUNT(IF(status='PENDING',1,NULL)) pending,
                    COUNT(IF(status='NEEDS_REVISION',1,NULL)) revision,COUNT(IF(status='APPROVED',1,NULL)) approved,
                    COUNT(IF(status='REJECTED',1,NULL)) rejected,COUNT(IF(status='CANCELLED',1,NULL)) cancelled
                FROM CATALOG_SUBMISSION WHERE owner_no=:member
                """).param("member", member).query(SubmissionTotals.class).single();
        // 제보 DATETIME은 UTC로 저장하고 입력한 기간은 KST 날짜 경계로 해석한다.
        var rows = db.sql("""
                SELECT s.id,s.status,r.payload->>'$.sake.ko' nameKo,r.payload->>'$.sake.ja' nameJa,
                    COALESCE(b.name_ko,b.name_ja,r.payload->>'$.brewery.proposed.ko',r.payload->>'$.brewery.proposed.ja') brewery,
                    IF(att.status='READY',att.id,NULL) attachment,s.created_at createdAt,s.updated_at updatedAt,
                    e.created_at reviewedAt,IF(a.status='WITHDRAWN',NULL,e.actor_no) reviewer,e.reason,p.sake_no sakeNo
                FROM CATALOG_SUBMISSION s
                LEFT JOIN SUBMISSION_REVISION r ON r.submission_id=s.id AND r.revision_no=s.current_revision_no
                LEFT JOIN BREWERY b ON b.no=r.payload->>'$.brewery.existingNo'
                LEFT JOIN SUBMISSION_ATTACHMENT att ON att.submission_id=s.id AND att.id=r.attachment_id
                LEFT JOIN SUBMISSION_EVENT e ON e.id=(SELECT MAX(ev.id) FROM SUBMISSION_EVENT ev
                    WHERE ev.submission_id=s.id AND ev.actor_role='ADMIN')
                LEFT JOIN MEMBER a ON a.no=e.actor_no
                LEFT JOIN SUBMISSION_APPROVAL p ON p.submission_id=s.id
                WHERE s.owner_no=:member AND (:status IS NULL OR s.status=:status)
                    AND (:start IS NULL OR s.created_at>=:start) AND (:end IS NULL OR s.created_at<:end)
                ORDER BY s.created_at DESC,s.id DESC LIMIT 21 OFFSET :offset
                """).param("member", member).param("status", status == null ? null : status.name())
                .param("start", from == null ? null : from.atStartOfDay().minusHours(9))
                .param("end", through == null ? null : through.plusDays(1).atStartOfDay().minusHours(9))
                .param("offset", offset(page)).query(Submission.class).list();
        return new Submissions(totals, page(rows, page));
    }

    public Page<Audit> audit(Jwt jwt, long member, int page) {
        authorize(jwt, member);
        var rows = db.sql("""
                SELECT l.id,IF(a.status='WITHDRAWN',NULL,l.actor_no) actor,l.occurred_epoch AS `at`,l.operation,l.reason,
                       l.before_status beforeStatus,l.after_status afterStatus,l.before_class beforeClass,
                       l.after_class afterClass,l.revoked_count revokedCount
                FROM MEMBER_ADMIN_AUDIT l JOIN MEMBER a ON a.no=l.actor_no
                WHERE l.target_no=:member ORDER BY l.id DESC LIMIT 21 OFFSET :offset
                """).param("member", member).param("offset", offset(page)).query(Audit.class).list();
        return page(rows, page);
    }

    private String authorize(Jwt jwt, long member) {
        lifecycle.requireReader(jwt);
        return db.sql("SELECT status FROM MEMBER WHERE no=:member").param("member", member).query(String.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
    }

    private void activeData(Jwt jwt, long member) {
        if ("WITHDRAWN".equals(authorize(jwt, member)))
            throw new ResponseStatusException(HttpStatus.GONE, "탈퇴 회원의 개인 서비스 기록을 열람할 수 없습니다.");
    }

    private static int offset(int page) {
        if (page < 0 || page > 10_000) throw new IllegalArgumentException("페이지 범위를 확인해 주세요.");
        return page * SIZE;
    }

    private static <T> Page<T> page(List<T> rows, int current) {
        return new Page<>(rows.stream().limit(SIZE).toList(), rows.size() > SIZE ? current + 1 : null);
    }

    private long now() { return clock.instant().getEpochSecond(); }
}
