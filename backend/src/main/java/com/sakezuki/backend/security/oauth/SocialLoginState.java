package com.sakezuki.backend.security.oauth;

import java.io.Serial;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.io.Serializable;
import java.time.Instant;

public record SocialLoginState(SocialSignupDTO signup, Long memberNo, Instant expiresAt) implements Serializable {
    @Serial
    private static final long serialVersionUID = 0L;

    public static final String KEY = "socialLoginState";
    public static final String CONNECTION_KEY = "socialLoginConnectionNo";

    public record Login(Long memberNo, Long connectionNo) {}

    public static SocialLoginState read(HttpServletRequest request, boolean consume) {
        return readPending(request, consume).state;
    }

    public static Login consumeLogin(HttpServletRequest request) {
        var pending = readPending(request, true);
        if (pending.state.memberNo == null || pending.connectionNo == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "소셜 로그인을 다시 시작해 주세요.");
        return new Login(pending.state.memberNo, pending.connectionNo);
    }

    private record Pending(SocialLoginState state, Long connectionNo) {}

    private static Pending readPending(HttpServletRequest request, boolean consume) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            synchronized (session) {
                try {
                    Object value = session.getAttribute(KEY);
                    if (value instanceof SocialLoginState state && state.expiresAt.isAfter(Instant.now())) {
                        var valueOfConnection = session.getAttribute(CONNECTION_KEY);
                        if (consume) {
                            session.removeAttribute(KEY);
                            session.removeAttribute(CONNECTION_KEY);
                        }
                        return new Pending(state, valueOfConnection instanceof Long connection ? connection : null);
                    }
                    session.removeAttribute(KEY);
                    session.removeAttribute(CONNECTION_KEY);
                } catch (IllegalStateException ignored) { /* Concurrent completion. */ }
            }
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인 정보가 만료되었습니다. 소셜 로그인을 다시 시작해 주세요.");
    }
}
