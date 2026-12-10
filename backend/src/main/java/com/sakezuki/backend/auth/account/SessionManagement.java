package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.mapper.RefreshTokenMapper;
import com.sakezuki.backend.auth.mapper.RefreshTokenMapper.SessionInfo;
import com.sakezuki.backend.auth.service.RefreshTokenService;
import com.sakezuki.backend.auth.service.RefreshTokenService.Revocation;
import com.sakezuki.backend.member.service.MemberService;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class SessionManagement {
    private final RefreshTokenMapper families;
    private final RefreshTokenService tokens;
    private final MemberService members;
    private final Clock clock;

    record Sessions(SessionInfo current, List<SessionInfo> others) {}
    record Change(int revoked, boolean currentRevoked) {}

    Sessions list(AccountSecurity.Session session) {
        var active = families.listActive(session.member(), clock.instant().getEpochSecond());
        var current = active.stream().filter(family -> session.family().equals(family.id())).findFirst().orElseThrow(SessionManagement::invalidSession);
        return new Sessions(current, active.stream().filter(family -> !session.family().equals(family.id())).toList());
    }

    @Transactional
    public Change revoke(AccountSecurity.Session session, String cookie, UUID id) {
        long now = lockCurrent(session, cookie);
        var target = families.findFamily(id.toString());
        if (target == null || target.memberNo() != session.member())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "로그인 세션을 찾을 수 없습니다.");
        int count = tokens.revokeFamilies(session.member(), List.of(target.id()), Revocation.SESSION_REVOKED, null, now);
        return new Change(count, count == 1 && target.id().equals(session.family()));
    }

    @Transactional
    public Change revokeMany(AccountSecurity.Session session, String cookie, boolean includeCurrent, boolean confirm) {
        if (!confirm) throw new IllegalArgumentException("로그아웃할 범위를 확인해 주세요.");
        long now = lockCurrent(session, cookie);
        var active = families.activeIds(session.member(), now);
        var targets = includeCurrent ? active : active.stream().filter(id -> !id.equals(session.family())).toList();
        int count = tokens.revokeFamilies(session.member(), targets,
                includeCurrent ? Revocation.ALL_SESSIONS_REVOKED : Revocation.OTHER_SESSIONS_REVOKED, null, now);
        return new Change(count, includeCurrent);
    }

    private long lockCurrent(AccountSecurity.Session session, String cookie) {
        if (!"ACTIVE".equals(members.lockStatus(session.member()))) throw invalidSession();
        var current = tokens.currentFamily(cookie);
        if (current == null || current.memberNo() != session.member() || !current.id().equals(session.family()))
            throw invalidSession();
        long now = clock.instant().getEpochSecond();
        if (current.expiresAt() <= now) throw invalidSession();
        return now;
    }

    private static ResponseStatusException invalidSession() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "현재 로그인 세션을 다시 확인해 주세요.");
    }
}
