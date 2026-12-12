package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.mapper.RefreshTokenMapper;
import com.sakezuki.backend.auth.service.RefreshTokenService;
import com.sakezuki.backend.security.jwt.JwtTokenProvider;
import java.time.Clock;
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
    enum Action { SUSPEND, RESUME, REVOKE_SESSIONS }
    enum Reason { SECURITY, ABUSE, SUPPORT, POLICY }
    enum Status { ACTIVE, SUSPENDED, WITHDRAWN }
    enum Kind { STANDARD, DEMO }

    record MemberView(long id, String status, String kind, boolean password, boolean google, boolean naver, int sessions) {}
    record Page(List<MemberView> items, Long nextAfter) {}
    record Change(String status, int sessionsRevoked) {}

    private static final String VIEW = """
            SELECT m.no, m.status, IF(m.demo_expires_at_epoch IS NULL,'STANDARD','DEMO'),
                   m.email IS NOT NULL AND m.password IS NOT NULL,
                   EXISTS(SELECT 1 FROM SOCIAL_ACCOUNT s WHERE s.member_no=m.no AND s.provider='GOOGLE'),
                   EXISTS(SELECT 1 FROM SOCIAL_ACCOUNT s WHERE s.member_no=m.no AND s.provider='NAVER'),
                   (SELECT COUNT(*) FROM AUTH_TOKEN_FAMILY f WHERE f.member_no=m.no AND NOT f.revoked AND f.expires_at_epoch>?)
            FROM MEMBER m
            """;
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

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemberView detail(Jwt jwt, long target) {
        requireReader(jwt);
        return db.query(VIEW + " WHERE m.no=?", MemberLifecycle::view, now(), target).stream().findFirst()
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Change change(Jwt jwt, long target, Action action, Reason reason) {
        enabled();
        if (action == null || reason == null) throw new IllegalArgumentException("조치와 사유를 선택해 주세요.");
        long actor = Long.parseLong(jwt.getSubject());
        // 관리 권한 검증 전에 공용 행을 잠가 동시 교차 정지를 직렬화한다.
        guard();
        String first = status(Math.min(actor, target), true);
        String second = actor == target ? first : status(Math.max(actor, target), true);
        requireAdmin(jwt, actor, actor <= target ? first : second, true);
        String before = target <= actor ? first : second;
        if (before == null) throw error(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다.");
        if (Status.WITHDRAWN.name().equals(before)) throw conflict();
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
            case REVOKE_SESSIONS -> revoked = revoke(target, RefreshTokenService.Revocation.ADMIN_SESSION_REVOCATION, time);
        }
        db.update("""
                INSERT INTO MEMBER_ADMIN_AUDIT(actor_no,target_no,operation,reason,before_status,after_status,revoked_count,occurred_epoch)
                VALUES (?,?,?,?,?,?,?,?)
                """, actor, target, action.name(), reason.name(), before, after, revoked, time);
        return new Change(after, revoked);
    }

    void guard() {
        if (db.queryForObject("SELECT id FROM MEMBER_LIFECYCLE_GUARD WHERE id=1 FOR UPDATE", Integer.class) != 1)
            throw new IllegalStateException("Member lifecycle guard missing");
    }

    void protectLastAdmin(long member) {
        if (adminRole(member, true) && db.queryForObject("""
                SELECT COUNT(*) FROM MEMBER m JOIN MEMBER_AUTHORITY r ON r.member_no=m.no
                WHERE m.status='ACTIVE' AND r.authority='ROLE_ADMIN'
                """, Integer.class) <= 1) throw conflict();
    }

    int revoke(long member, RefreshTokenService.Revocation reason, long time) {
        return refresh.revokeFamilies(member, families.activeIds(member, time), reason, null, time);
    }

    private void requireReader(Jwt jwt) {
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
                row.getBoolean(5), row.getBoolean(6), row.getInt(7));
    }

    private static ResponseStatusException conflict() {
        return error(HttpStatus.CONFLICT, "현재 회원 상태에서는 조치를 수행할 수 없습니다.");
    }

    private static ResponseStatusException error(HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }
}
