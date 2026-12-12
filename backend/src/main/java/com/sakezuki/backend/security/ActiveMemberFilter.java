package com.sakezuki.backend.security;

import com.sakezuki.backend.member.service.MemberService;
import com.sakezuki.backend.security.jwt.JwtTokenProvider;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@RequiredArgsConstructor
public class ActiveMemberFilter extends OncePerRequestFilter {
    public static final String ONBOARDING_REQUIRED = "onboardingRequired";
    public static final String CURRENT_MEMBER = "currentActiveMember";
    private static final Pattern FAMILY_ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();
    private static final RequestMatcher ONBOARDING_ACCESS = new OrRequestMatcher(
            PATHS.matcher(HttpMethod.GET, "/api/sake/**"),
            PATHS.matcher(HttpMethod.GET, "/api/images/sakes/*/*"),
            PATHS.matcher(HttpMethod.GET, "/api/examples/recommendations"),
            PATHS.matcher(HttpMethod.GET, "/api/examples/recommendations/*"),
            PATHS.matcher(HttpMethod.GET, "/api/auth/csrf"),
            PATHS.matcher(HttpMethod.GET, "/api/auth/signup-policy"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/refresh"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/logout"),
            PATHS.matcher(HttpMethod.GET, "/api/auth/sessions"),
            PATHS.matcher(HttpMethod.DELETE, "/api/auth/sessions/*"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/sessions/revoke-others"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/sessions/revoke-all"),
            PATHS.matcher(HttpMethod.GET, "/api/user/me"),
            PATHS.matcher(HttpMethod.GET, "/api/user/account"),
            PATHS.matcher(HttpMethod.GET, "/api/auth/account-security"),
            PATHS.matcher(HttpMethod.GET, "/api/auth/account-security/withdrawal/*"),
            PATHS.matcher(HttpMethod.GET, "/api/auth/member-features"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/account-security/withdrawal"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/account-security/withdrawal/*/confirm"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/account-security/withdrawal/receipt"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/account-security/intents"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/account-security/intents/*/password"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/account-security/intents/*/oauth"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/account-security/intents/*/confirm"),
            PATHS.matcher(HttpMethod.DELETE, "/api/auth/account-security/intents/*"),
            PATHS.matcher(HttpMethod.GET, "/api/user/onboarding"),
            PATHS.matcher(HttpMethod.PUT, "/api/user/onboarding/profile"),
            PATHS.matcher(HttpMethod.PUT, "/api/user/onboarding/preferences"),
            PATHS.matcher(HttpMethod.POST, "/api/user/onboarding/experience"),
            PATHS.matcher(HttpMethod.POST, "/api/user/onboarding/experience/confirm"),
            PATHS.matcher(HttpMethod.GET, "/api/user/onboarding/verification/policy"),
            PATHS.matcher(HttpMethod.GET, "/api/user/onboarding/verification"),
            PATHS.matcher(HttpMethod.POST, "/api/user/onboarding/verification"),
            PATHS.matcher(HttpMethod.GET, "/api/user/onboarding/verification/*"),
            PATHS.matcher(HttpMethod.POST, "/api/user/onboarding/verification/*/submit"),
            PATHS.matcher(HttpMethod.POST, "/api/user/onboarding/complete"));

    private final MemberService members;
    private final com.sakezuki.backend.auth.AuthProperties auth;
    private final com.sakezuki.backend.credit.CreditMapper credits;
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwt) {
            // A pre-family JWT can recover through the cookie Refresh endpoint.
            var claim = jwt.getToken().getClaims().get(JwtTokenProvider.FAMILY_CLAIM);
            var member = claim instanceof String family && FAMILY_ID.matcher(family).matches()
                    ? members.getSessionMember(Long.parseLong(jwt.getToken().getSubject()), family) : null;
            if (member == null || !"ACTIVE".equals(member.getStatus())
                    || member.getDemoExpiresAtEpoch() != null && !auth.allowsDemo(member.getDemoExpiresAtEpoch())) {
                response.setStatus(401);
                response.setContentType("application/json;charset=UTF-8");
                response.setHeader("Cache-Control", "no-store");
                response.getWriter().write("{\"message\":\"로그인 세션이 종료되었습니다. 다시 로그인해 주세요.\"}");
                return;
            }
            request.setAttribute(CURRENT_MEMBER, member);
            boolean required = member.isOnboardingSignup() && !credits.onboardingCreditComplete(member.getNo());
            request.setAttribute(ONBOARDING_REQUIRED, required);
            if (required && !ONBOARDING_ACCESS.matches(request)) {
                response.setStatus(403);
                response.setContentType("application/json;charset=UTF-8");
                response.setHeader("Cache-Control", "no-store");
                response.getWriter().write("{\"message\":\"온보딩 완료 후 이용할 수 있습니다.\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
