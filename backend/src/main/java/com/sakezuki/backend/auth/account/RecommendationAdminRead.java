package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.recommend.PairingFood;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class RecommendationAdminRead {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final int PAGE_SIZE = 30;
    private static final String FROM = """
            FROM RECOMMEND_REQUEST q JOIN MEMBER m ON m.no=q.member_no
            """;
    private static final String BASE_FILTER = """
            WHERE q.created_at_epoch>=:start AND q.created_at_epoch<:end AND m.status<>'WITHDRAWN'
            """;
    private static final String SNAPSHOT = MemberAdminRead.SNAPSHOT;
    private static final String VISIBLE_INPUT = "(q.status<>'COMPLETED' OR (" + SNAPSHOT + "))";
    private static final String CREDIT = """
            LEFT JOIN CREDIT_LEDGER r ON r.member_no=q.member_no AND r.reference_id=q.id AND r.kind='RESERVE'
            LEFT JOIN CREDIT_LEDGER c ON c.member_no=q.member_no AND c.reference_id=q.id AND c.kind='COMMIT'
            LEFT JOIN CREDIT_LEDGER f ON f.member_no=q.member_no AND f.reference_id=q.id AND f.kind='REFUND'
            """;
    private static final String OUTCOMES = """
            COUNT(*) requested, COUNT(IF(q.status='COMPLETED',1,NULL)) completed,
            COUNT(IF(q.status='FAILED',1,NULL)) failed, COUNT(IF(q.status='TIMED_OUT',1,NULL)) timedOut,
            COUNT(IF(q.status='RESERVED',1,NULL)) reserved
            """;
    private static final String SPENT = """
            COALESCE(SUM(IF(c.id IS NOT NULL AND f.id IS NULL,-r.delta,0)),0) spent
            """;
    private static final String ELAPSED = """
            q.completed_at_epoch IS NOT NULL AND q.completed_at_epoch>=q.created_at_epoch
            """;

    private final MemberLifecycle lifecycle;
    private final MemberAdminRead memberRead;
    private final RecommendationObservationRead observations;
    private final JdbcClient db;
    private final Clock clock;

    enum Scope { GENERAL, OPERATIONS, TEST, UNCLASSIFIED, ALL }
    enum Status { RESERVED, COMPLETED, FAILED, TIMED_OUT }
    record Cursor(long createdAt, UUID id) {}
    record Search(LocalDate from, LocalDate through, Scope scope, Status status, Long memberNo,
                  String food, UUID requestId, Cursor after) {}
    record Member(long memberNo, String displayName, String accountClass, boolean demo) {}
    record Row(String id, long memberNo, String displayName, String accountClass, boolean demo, String kind,
               String input, long createdAt, String status, Integer resultCount, String creditState, Long charged) {}
    record Page(List<Row> items, Cursor next) {}
    record LedgerEvent(String kind, long quantity, long occurredAt) {}
    record Detail(Member member, MemberAdminRead.PairingDetail pairing, List<LedgerEvent> events, Long completedSeconds,
                  com.sakezuki.backend.recommend.observation.RecommendationObservation.Metrics observation) {}
    record Totals(long requested, long completed, long failed, long timedOut, long reserved, long members, long spent) {}
    record Day(LocalDate date, long requested, long completed, long failed, long timedOut, long reserved) {}
    record Food(String label, long requested, long completed) {}
    record Sake(long sakeNo, String savedName, boolean catalogExists, long appearances, long requests,
                long firstPlace, double averageRank) {}
    record Timing(long samples, Double averageSeconds, Long p50Seconds, Long p95Seconds) {}
    record Cache(long ready, long pending, long expired) {}
    record Analytics(LocalDate from, LocalDate through, Scope scope, Totals totals, List<Day> days,
                     long foodRequests, List<Food> foods, List<Sake> sakes, Timing timing, Cache cache,
                     RecommendationObservationRead.Analytics observation) {}

    private record Window(LocalDate from, LocalDate through, long start, long end, long now) {
        Map<String, Object> params() {
            return new HashMap<>(Map.of("start", start, "end", end, "now", now));
        }
    }

    @Transactional(readOnly = true, timeout = 8)
    public Page search(Jwt jwt, Search filters) {
        lifecycle.requireReader(jwt);
        var window = window(filters.from(), filters.through());
        var args = window.params();
        var where = new StringBuilder(BASE_FILTER + scope(filters.scope(), args));
        if (filters.memberNo() != null) {
            if (filters.memberNo() < 1) throw invalid("회원번호를 확인해 주세요.");
            where.append(" AND q.member_no=:member");
            args.put("member", filters.memberNo());
        }
        if (filters.status() != null) {
            where.append(" AND q.status=:status");
            args.put("status", filters.status().name());
        }
        if (filters.requestId() != null) {
            where.append(" AND q.id=:id");
            args.put("id", filters.requestId().toString());
        }
        String food = filters.food() == null ? "" : filters.food().strip();
        if (food.length() > 120) throw invalid("음식명은 120자 이내로 입력해 주세요.");
        if (!food.isEmpty()) {
            where.append(" AND q.kind='SAKE' AND ").append(VISIBLE_INPUT).append(" AND LOCATE(:food,q.input_value)>0");
            args.put("food", food);
        }
        if (filters.after() != null) {
            var cursor = filters.after();
            if (cursor.id() == null || cursor.createdAt() < window.start() || cursor.createdAt() >= window.end())
                throw invalid("페이지 위치를 확인해 주세요.");
            where.append(" AND (q.created_at_epoch<:afterTime OR (q.created_at_epoch=:afterTime AND q.id<:afterId))");
            args.put("afterTime", cursor.createdAt());
            args.put("afterId", cursor.id().toString());
        }
        args.put("limit", PAGE_SIZE + 1);
        // 먼저 요청 키만 페이지로 자른 뒤 스냅샷과 원장을 조회한다.
        String sql = "WITH page AS (SELECT q.id " + FROM + where
                + " ORDER BY q.created_at_epoch DESC,q.id DESC LIMIT :limit) "
                + """
                SELECT q.id,q.member_no memberNo,COALESCE(NULLIF(o.display_name,''),NULLIF(m.name,'')) displayName,
                    m.account_class accountClass,m.demo_expires_at_epoch IS NOT NULL demo,q.kind,
                    IF(%1$s,q.input_value,NULL) input,q.created_at_epoch createdAt,q.status,
                    IF(%2$s,JSON_LENGTH(JSON_EXTRACT(q.result_snapshot,IF(q.kind='SAKE','$.recommendations','$.recommends'))),NULL) resultCount,
                    CASE WHEN f.id IS NOT NULL THEN 'REFUNDED'
                         WHEN c.id IS NOT NULL AND r.id IS NOT NULL THEN 'COMMITTED'
                         WHEN r.id IS NOT NULL AND q.status='RESERVED' THEN 'RESERVED'
                         WHEN q.status='COMPLETED' AND r.id IS NULL AND q.credit_grant_id IS NULL AND q.debit_cost IS NULL THEN 'NO_CHARGE'
                         ELSE 'UNRECORDED' END creditState,
                    IF(c.id IS NOT NULL AND r.id IS NOT NULL AND f.id IS NULL,-r.delta,NULL) charged
                """.formatted(VISIBLE_INPUT, SNAPSHOT) + FROM
                + " JOIN page p ON p.id=q.id LEFT JOIN MEMBER_ONBOARDING o ON o.member_no=m.no "
                + CREDIT + " ORDER BY q.created_at_epoch DESC,q.id DESC";
        var rows = db.sql(sql).params(args).query(Row.class).list();
        var items = rows.stream().limit(PAGE_SIZE).toList();
        Cursor next = null;
        if (rows.size() > PAGE_SIZE) {
            Row last = items.getLast();
            next = new Cursor(last.createdAt(), UUID.fromString(last.id()));
        }
        return new Page(items, next);
    }

    @Transactional(readOnly = true, timeout = 8)
    public Detail detail(Jwt jwt, UUID id) {
        lifecycle.requireReader(jwt);
        var member = db.sql("""
                SELECT m.no memberNo,COALESCE(NULLIF(o.display_name,''),NULLIF(m.name,'')) displayName,
                       m.account_class accountClass,m.demo_expires_at_epoch IS NOT NULL demo
                """ + FROM + """
                LEFT JOIN MEMBER_ONBOARDING o ON o.member_no=m.no
                WHERE q.id=:id AND m.status<>'WITHDRAWN'
                """).param("id", id.toString()).query(Member.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "추천 요청을 찾을 수 없습니다."));
        var pairing = memberRead.pairing(jwt, member.memberNo(), id);
        var events = db.sql("""
                SELECT kind,ABS(delta) quantity,created_at_epoch occurredAt
                FROM CREDIT_LEDGER WHERE member_no=:member AND reference_id=:id
                    AND kind IN ('RESERVE','COMMIT','REFUND')
                ORDER BY created_at_epoch,id
                """).param("member", member.memberNo()).param("id", id.toString()).query(LedgerEvent.class).list();
        var seconds = db.sql("SELECT completed_at_epoch-created_at_epoch FROM RECOMMEND_REQUEST q WHERE q.id=:id"
                + " AND q.status='COMPLETED' AND " + ELAPSED)
                .param("id", id.toString()).query(Long.class).optional().orElse(null);
        return new Detail(member, pairing, events, seconds, observations.detail(id.toString(), clock.instant().getEpochSecond()));
    }

    @Transactional(readOnly = true, timeout = 8)
    public Analytics analytics(Jwt jwt, LocalDate from, LocalDate through, Scope selectedScope) {
        lifecycle.requireReader(jwt);
        var window = window(from, through);
        var args = window.params();
        String where = BASE_FILTER + scope(selectedScope, args);
        var totals = db.sql("SELECT " + OUTCOMES + ", COUNT(DISTINCT q.member_no) members," + SPENT
                + FROM + CREDIT + where).params(args).query(Totals.class).single();
        var days = days(window, args, where);
        long foodRequests = db.sql("SELECT COUNT(*) " + FROM + where + " AND q.kind='SAKE'")
                .params(args).query(Long.class).single();
        var foods = foods(args, where);
        var sakes = sakes(args, where);
        var timing = db.sql("""
                WITH sample AS (
                    SELECT q.completed_at_epoch-q.created_at_epoch seconds
                """ + FROM + where + " AND q.status='COMPLETED' AND " + ELAPSED + """
                ), ranked AS (
                    SELECT seconds,CUME_DIST() OVER (ORDER BY seconds) fraction FROM sample
                )
                SELECT COUNT(*) samples,AVG(seconds) averageSeconds,
                       MIN(IF(fraction>=0.50,seconds,NULL)) p50Seconds,
                       MIN(IF(fraction>=0.95,seconds,NULL)) p95Seconds FROM ranked
                """).params(args).query(Timing.class).single();
        var cache = db.sql("""
                SELECT COUNT(IF(expires_at>:now AND payload IS NOT NULL,1,NULL)) ready,
                       COUNT(IF(expires_at>:now AND payload IS NULL,1,NULL)) pending,
                       COUNT(IF(expires_at<=:now,1,NULL)) expired
                FROM RECOMMEND_CANDIDATE_EVALUATION
                """).param("now", window.now()).query(Cache.class).single();
        return new Analytics(window.from(), window.through(), selectedScope, totals, days, foodRequests, foods, sakes, timing, cache,
                observations.analytics(FROM, where, args));
    }

    private List<Day> days(Window window, Map<String, Object> args, String where) {
        // UTC epoch을 고정 KST 오프셋 버킷으로 변환해 MySQL 세션 타임존에 의존하지 않는다.
        var grouped = db.sql("SELECT (q.created_at_epoch+32400) DIV 86400 dayNumber," + OUTCOMES
                + FROM + where + " GROUP BY dayNumber").params(args)
                .query((rs, row) -> new Day(LocalDate.ofEpochDay(rs.getLong("dayNumber")), rs.getLong("requested"),
                        rs.getLong("completed"), rs.getLong("failed"), rs.getLong("timedOut"), rs.getLong("reserved"))).list();
        var lookup = new HashMap<LocalDate, Day>();
        grouped.forEach(day -> lookup.put(day.date(), day));
        return window.from().datesUntil(window.through().plusDays(1))
                .map(date -> lookup.getOrDefault(date, new Day(date, 0, 0, 0, 0, 0))).toList();
    }

    private List<Food> foods(Map<String, Object> args, String where) {
        // 레거시 자유 입력은 알려진 음식으로 검증된 값만 집계하고 취향 조건은 임의 병합하지 않는다.
        var labels = db.sql("""
                SELECT CONVERT(grouped.raw_label USING utf8mb4) label,grouped.requested,grouped.completed
                FROM (SELECT CAST(q.input_value AS BINARY) raw_label,COUNT(*) requested,
                             COUNT(IF(q.status='COMPLETED',1,NULL)) completed
                """ + FROM + where + " AND q.kind='SAKE' AND " + VISIBLE_INPUT
                + " GROUP BY raw_label) grouped")
                .params(args).query(Food.class).list();
        var groups = new HashMap<String, Food>();
        for (Food row : labels) {
            if (row.label() == null) continue;
            String label;
            try {
                label = PairingFood.parse(row.label()).display();
            } catch (ResponseStatusException ignored) {
                continue;
            }
            groups.merge(label, new Food(label, row.requested(), row.completed()), (a, b) ->
                    new Food(label, a.requested() + b.requested(), a.completed() + b.completed()));
        }
        return groups.values().stream()
                .sorted(Comparator.comparingLong(Food::requested).reversed().thenComparing(Food::label)).limit(20).toList();
    }

    private List<Sake> sakes(Map<String, Object> args, String where) {
        // 순위는 당시 스냅샷 배열 순서다. 역방향 요청의 선택 상품은 노출로 집계하지 않는다.
        return db.sql("""
                WITH exposure AS (
                    SELECT j.sakeNo,MAX(j.savedName) savedName,COUNT(*) appearances,COUNT(DISTINCT q.id) requests,
                           COUNT(IF(j.saved_rank=1,1,NULL)) firstPlace,AVG(j.saved_rank) averageRank
                """ + FROM + """
                    JOIN JSON_TABLE(
                        IF(q.kind='SAKE' AND (%s),q.result_snapshot,JSON_OBJECT()),
                        '$.recommendations[*]' COLUMNS (
                            sakeNo BIGINT PATH '$.no' NULL ON EMPTY NULL ON ERROR,
                            savedName VARCHAR(255) PATH '$.nameKo' NULL ON EMPTY NULL ON ERROR,
                            saved_rank FOR ORDINALITY
                        )
                    ) j ON j.sakeNo>0
                """.formatted(SNAPSHOT) + where + """
                    GROUP BY j.sakeNo ORDER BY appearances DESC,j.sakeNo LIMIT 20
                )
                SELECT e.*,s.no IS NOT NULL catalogExists
                FROM exposure e LEFT JOIN SAKE s ON s.no=e.sakeNo
                ORDER BY e.appearances DESC,e.sakeNo
                """).params(args).query(Sake.class).list();
    }

    private static String scope(Scope selected, Map<String, Object> args) {
        if (selected == null || selected == Scope.ALL) return "";
        args.put("account", selected.name());
        return " AND m.account_class=:account" + (selected == Scope.GENERAL ? " AND m.demo_expires_at_epoch IS NULL" : "");
    }

    private Window window(LocalDate from, LocalDate through) {
        var instant = clock.instant();
        LocalDate today = instant.atZone(KST).toLocalDate();
        LocalDate last = through == null ? today : through;
        LocalDate minimum = LocalDate.of(1970, 1, 2);
        if (last.isBefore(minimum) || last.isAfter(today)) throw invalid("종료일을 확인해 주세요.");
        LocalDate first = from == null ? last.minusDays(29) : from;
        long days = ChronoUnit.DAYS.between(first, last);
        if (days < 0 || days >= 90 || first.isBefore(minimum))
            throw invalid("조회 기간은 오늘까지 최대 90일입니다.");
        return new Window(first, last, first.atStartOfDay(KST).toEpochSecond(),
                last.plusDays(1).atStartOfDay(KST).toEpochSecond(), instant.getEpochSecond());
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
