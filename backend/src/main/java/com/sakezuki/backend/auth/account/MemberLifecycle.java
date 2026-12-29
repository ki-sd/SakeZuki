package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.mapper.RefreshTokenMapper;
import com.sakezuki.backend.auth.service.RefreshTokenService;
import com.sakezuki.backend.security.jwt.JwtTokenProvider;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class MemberLifecycle {
    enum Action { SUSPEND, RESUME, REVOKE_SESSIONS, CLASSIFY }
    enum Reason { SECURITY, ABUSE, SUPPORT, POLICY }
    enum Status { ACTIVE, SUSPENDED, WITHDRAWN }
    enum Kind { STANDARD, DEMO }
    enum AccountClass { GENERAL, OPERATIONS, TEST, UNCLASSIFIED }
    enum Method { PASSWORD, GOOGLE, NAVER, DEMO }
    enum Sort { NEWEST, OLDEST, NUMBER }
    record Search(String q, Status status, Kind kind, AccountClass accountClass, Method method, Boolean onboarded,
                  Boolean admin, LocalDate from, LocalDate through, Sort sort, Long after) {}
    record Locked(String status, AccountClass accountClass, long revision) {}

    record MemberView(long id, String status, String kind, boolean password, boolean google, boolean naver, int sessions,
                      String name, String email, LocalDateTime joinedAt, AccountClass accountClass, long revision,
                      boolean admin, boolean onboarded, Long withdrawnAt, boolean onboardingRequired) {}
    record Page(List<MemberView> items, Long nextAfter) {}
    record Change(String status, int sessionsRevoked) {}

    private static final String NAME = "COALESCE(NULLIF(o.display_name,''),NULLIF(m.name,''))";
    private static final String ONBOARDED = "(o.stage='COMPLETE' AND o.onboarding_completed_epoch IS NOT NULL)";
    private static final String ADMIN = "EXISTS(SELECT 1 FROM MEMBER_AUTHORITY a WHERE a.member_no=m.no AND a.authority='ROLE_ADMIN')";
    private static final String PASSWORD = "(m.email IS NOT NULL AND m.password IS NOT NULL)";
    private static final String GOOGLE = "EXISTS(SELECT 1 FROM SOCIAL_ACCOUNT s WHERE s.member_no=m.no AND s.provider='GOOGLE')";
    private static final String NAVER = "EXISTS(SELECT 1 FROM SOCIAL_ACCOUNT s WHERE s.member_no=m.no AND s.provider='NAVER')";
    private static final String VIEW = """
            SELECT m.no,m.status,IF(m.demo_expires_at_epoch IS NULL,'STANDARD','DEMO'),
                   m.status<>'WITHDRAWN' AND %s,m.status<>'WITHDRAWN' AND %s,m.status<>'WITHDRAWN' AND %s,
                   IF(m.status='WITHDRAWN',0,(SELECT COUNT(*) FROM AUTH_TOKEN_FAMILY f
                     WHERE f.member_no=m.no AND NOT f.revoked AND f.expires_at_epoch>?)),
                   IF(m.status='WITHDRAWN',NULL,%s),IF(m.status='WITHDRAWN',NULL,m.email),m.created_at,
                   m.account_class,m.admin_revision,%s,COALESCE(%s,FALSE),w.confirmed_epoch,m.onboarding_signup
            FROM MEMBER m LEFT JOIN MEMBER_ONBOARDING o ON o.member_no=m.no
            LEFT JOIN MEMBER_WITHDRAWAL w ON w.member_no=m.no
            """.formatted(PASSWORD, GOOGLE, NAVER, NAME, ADMIN, ONBOARDED);
    private final JdbcTemplate db;
    private final Clock clock;
    private final RefreshTokenService refresh;
    private final RefreshTokenMapper families;
    private final MemberLifecycleProperties properties;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Page list(Jwt jwt, long after, int limit, Long id, Status status, Kind kind) {
        requireReader(jwt);
        if (after < 0 || limit < 1 || limit > 100 || id != null && id <= 0)
            throw new IllegalArgumentException("회원 번호와 페이지 범위를 확인해 주세요.");
        var rows = db.query(VIEW + """
                WHERE m.no>? AND (? IS NULL OR m.no=?) AND (? IS NULL OR m.status=?)
                  AND (? IS NULL OR (m.demo_expires_at_epoch IS NULL)=?)
                ORDER BY m.no LIMIT ?
                """, MemberLifecycle::view, now(), after, id, id, status == null ? null : status.name(),
                status == null ? null : status.name(), kind == null ? null : kind.name(), kind == Kind.STANDARD, limit + 1);
        var items = List.copyOf(rows.subList(0, Math.min(limit, rows.size())));
        return new Page(items, rows.size() > limit ? items.getLast().id() : null);
    }

    @Transactional(readOnly = true)
    public Page search(Jwt jwt, Search input) {
        requireReader(jwt);
        long after = input.after() == null ? 0 : input.after();
        var sort = input.sort() == null ? Sort.NEWEST : input.sort();
        String q = input.q() == null ? "" : input.q().strip();
        if (after < 0 || q.length() > 255 || q.codePoints().anyMatch(Character::isISOControl)
                || input.from() != null && input.through() != null && input.from().isAfter(input.through())
                || input.from() != null && (input.from().getYear() < 1000 || input.from().getYear() > 9998)
                || input.through() != null && (input.through().getYear() < 1000 || input.through().getYear() > 9998))
            throw new IllegalArgumentException("회원 검색 조건을 확인해 주세요.");
        var sql = new StringBuilder(VIEW + " WHERE 1=1");
        var args = new ArrayList<Object>();
        args.add(now());
        if (q.matches("#?[0-9]+")) {
            try { condition(sql, args, "m.no=?", Long.parseLong(q.replace("#", ""))); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("회원 번호를 확인해 주세요."); }
        } else if (!q.isEmpty()) {
            sql.append(" AND m.status<>'WITHDRAWN' AND (LOCATE(?,").append(NAME).append(")>0 OR LOCATE(?,m.email)>0)");
            args.add(q);
            args.add(q);
        }
        if (input.status() != null) condition(sql, args, "m.status=?", input.status().name());
        if (input.kind() != null) condition(sql, args, "(m.demo_expires_at_epoch IS NULL)=?", input.kind() == Kind.STANDARD);
        if (input.accountClass() != null) condition(sql, args, "m.account_class=?", input.accountClass().name());
        if (input.onboarded() != null) condition(sql, args, "COALESCE(" + ONBOARDED + ",FALSE)=?", input.onboarded());
        if (input.admin() != null) condition(sql, args, ADMIN + "=?", input.admin());
        if (input.from() != null) condition(sql, args, "m.created_at>=?", input.from().atStartOfDay());
        if (input.through() != null) condition(sql, args, "m.created_at<?", input.through().plusDays(1).atStartOfDay());
        if (input.method() != null) {
            sql.append(" AND m.status<>'WITHDRAWN' AND ").append(switch (input.method()) {
                case PASSWORD -> PASSWORD;
                case GOOGLE -> GOOGLE;
                case NAVER -> NAVER;
                case DEMO -> "m.demo_expires_at_epoch IS NOT NULL";
            });
        }
        if (after > 0 && sort == Sort.NUMBER) condition(sql, args, "m.no>?", after);
        if (after > 0 && sort != Sort.NUMBER) {
            var cursor = db.query("SELECT created_at FROM MEMBER WHERE no=?",
                    (rs, i) -> rs.getObject(1, LocalDateTime.class), after);
            if (cursor.isEmpty()) throw conflict();
            var date = cursor.getFirst();
            // 가입일이 기록되지 않은 행도 MySQL의 기본 NULL 순서에 맞춰 커서를 이어간다.
            if (sort == Sort.NEWEST && date == null) condition(sql, args, "m.created_at IS NULL AND m.no<?", after);
            if (sort == Sort.OLDEST && date == null) condition(sql, args, "(m.created_at IS NOT NULL OR m.no>?)", after);
            if (date != null) {
                sql.append(sort == Sort.NEWEST
                        ? " AND (m.created_at IS NULL OR m.created_at<? OR (m.created_at=? AND m.no<?))"
                        : " AND (m.created_at>? OR (m.created_at=? AND m.no>?))");
                args.add(date);
                args.add(date);
                args.add(after);
            }
        }
        sql.append(switch (sort) {
            case NEWEST -> " ORDER BY m.created_at DESC,m.no DESC";
            case OLDEST -> " ORDER BY m.created_at,m.no";
            case NUMBER -> " ORDER BY m.no";
        }).append(" LIMIT 31");
        var rows = db.query(sql.toString(), MemberLifecycle::view, args.toArray());
        return new Page(rows.stream().limit(30).toList(), rows.size() > 30 ? rows.get(29).id() : null);
    }

    private static void condition(StringBuilder sql, List<Object> args, String expression, Object value) {
        sql.append(" AND ").append(expression);
        args.add(value);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemberView detail(Jwt jwt, long target) {
        requireReader(jwt);
        return db.query(VIEW + " WHERE m.no=?", MemberLifecycle::view, now(), target).stream().findFirst()
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Change change(Jwt jwt, long target, Action action, Reason reason, Long revision, AccountClass classification) {
        enabled();
        if (action == null || reason == null || revision == null || revision < 0
                || (action == Action.CLASSIFY) != (classification != null)) throw new IllegalArgumentException("조치와 사유를 선택해 주세요.");
        long actor = Long.parseLong(jwt.getSubject());
        // 관리 권한 검증 전에 공용 행을 잠가 동시 교차 정지를 직렬화한다.
        guard();
        Locked first = lock(Math.min(actor, target));
        Locked second = actor == target ? first : lock(Math.max(actor, target));
        Locked acting = actor <= target ? first : second;
        requireAdmin(jwt, actor, acting == null ? null : acting.status(), true);
        Locked member = target <= actor ? first : second;
        if (member == null) throw error(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다.");
        String before = member.status();
        if (Status.WITHDRAWN.name().equals(before) || member.revision() != revision) throw conflict();
        long time = now();
        int revoked = 0;
        String after = before;
        switch (action) {
            case SUSPEND -> {
                if (actor == target || !Status.ACTIVE.name().equals(before)) throw conflict();
                protectLastAdmin(target);
                after = Status.SUSPENDED.name();
                db.update("UPDATE MEMBER SET status=? WHERE no=?", after, target);
                revoked = revoke(target, RefreshTokenService.Revocation.MEMBER_SUSPENSION, time);
            }
            case RESUME -> {
                if (!Status.SUSPENDED.name().equals(before)) throw conflict();
                after = Status.ACTIVE.name();
                db.update("UPDATE MEMBER SET status=? WHERE no=?", after, target);
            }
            case REVOKE_SESSIONS -> {
                revoked = revoke(target, RefreshTokenService.Revocation.ADMIN_SESSION_REVOCATION, time);
                if (revoked == 0) return new Change(after, 0);
            }
            case CLASSIFY -> {
                if (classification == member.accountClass()) return new Change(after, 0);
                db.update("UPDATE MEMBER SET account_class=? WHERE no=?", classification.name(), target);
            }
        }
        db.update("UPDATE MEMBER SET admin_revision=admin_revision+1 WHERE no=?", target);
        db.update("""
                INSERT INTO MEMBER_ADMIN_AUDIT(actor_no,target_no,operation,reason,before_status,after_status,revoked_count,occurred_epoch,
                    before_class,after_class)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, actor, target, action.name(), reason.name(), before, after, revoked, time,
                classification == null ? null : member.accountClass().name(), classification == null ? null : classification.name());
        return new Change(after, revoked);
    }

    void guard() {
        if (db.queryForObject("SELECT id FROM MEMBER_LIFECYCLE_GUARD WHERE id=1 FOR UPDATE", Integer.class) != 1)
            throw new IllegalStateException("Member lifecycle guard missing");
    }

    void protectLastAdmin(long member) {
        if (adminRole(member, true) && db.queryForObject("""
                SELECT COUNT(*) FROM MEMBER m JOIN MEMBER_AUTHORITY r ON r.member_no=m.no
                WHERE m.status='ACTIVE' AND r.authority='ROLE_ADMIN' AND m.no<>? AND m.demo_expires_at_epoch IS NULL
                  AND (NOT m.onboarding_signup OR EXISTS (
                    SELECT 1 FROM MEMBER_ONBOARDING o WHERE o.member_no=m.no AND o.stage='COMPLETE'
                      AND o.onboarding_completed_epoch IS NOT NULL AND
                      (m.initial_benefit_limited OR EXISTS (
                        SELECT 1 FROM CREDIT_LEDGER l JOIN CREDIT_GRANT g
                          ON g.member_no=l.member_no AND g.id=l.credit_grant_id
                        WHERE l.member_no=m.no AND l.reference_id='INITIAL' AND l.kind='GRANT' AND l.delta>0
                          AND g.source='ONBOARDING_FREE' AND g.reference_id='INITIAL' AND g.issued_amount=l.delta))))
                """, Integer.class, member) == 0) throw conflict();
    }

    int revoke(long member, RefreshTokenService.Revocation reason, long time) {
        return refresh.revokeFamilies(member, families.activeIds(member, time), reason, null, time);
    }

    void requireReader(Jwt jwt) {
        enabled();
        long actor = Long.parseLong(jwt.getSubject());
        requireAdmin(jwt, actor, status(actor, false), false);
    }

    private void requireAdmin(Jwt jwt, long actor, String status, boolean lock) {
        if (!Status.ACTIVE.name().equals(status))
            throw error(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.");
        String familyId = jwt.getClaimAsString(JwtTokenProvider.FAMILY_CLAIM);
        var family = familyId == null ? null : lock ? families.lockFamily(familyId) : families.findFamily(familyId);
        if (family == null || family.memberNo() != actor || family.revoked() || family.expiresAt() <= now())
            throw error(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.");
        if (!adminRole(actor, lock)) throw error(HttpStatus.FORBIDDEN, "관리자 권한이 필요합니다.");
    }

    private boolean adminRole(long member, boolean lock) {
        return !db.queryForList("SELECT authority FROM MEMBER_AUTHORITY WHERE member_no=? AND authority='ROLE_ADMIN'"
                + (lock ? " FOR UPDATE" : ""), String.class, member).isEmpty();
    }

    private Locked lock(long member) {
        return db.query("SELECT status,account_class,admin_revision FROM MEMBER WHERE no=? FOR UPDATE",
                (rs, i) -> new Locked(rs.getString(1), AccountClass.valueOf(rs.getString(2)), rs.getLong(3)), member)
                .stream().findFirst().orElse(null);
    }

    private String status(long member, boolean lock) {
        return db.queryForList("SELECT status FROM MEMBER WHERE no=?" + (lock ? " FOR UPDATE" : ""),
                String.class, member).stream().findFirst().orElse(null);
    }

    private void enabled() {
        if (!properties.isAdminEnabled()) throw error(HttpStatus.FORBIDDEN, "회원 관리를 이용할 수 없습니다.");
    }

    private long now() { return clock.instant().getEpochSecond(); }

    private static MemberView view(java.sql.ResultSet row, int number) throws java.sql.SQLException {
        return new MemberView(row.getLong(1), row.getString(2), row.getString(3), row.getBoolean(4),
                row.getBoolean(5), row.getBoolean(6), row.getInt(7), row.getString(8), row.getString(9),
                row.getObject(10, LocalDateTime.class), AccountClass.valueOf(row.getString(11)), row.getLong(12),
                row.getBoolean(13), row.getBoolean(14), row.getObject(15, Long.class), row.getBoolean(16));
    }

    private static ResponseStatusException conflict() {
        return error(HttpStatus.CONFLICT, "현재 회원 상태에서는 조치를 수행할 수 없습니다.");
    }

    private static ResponseStatusException error(HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }
}
