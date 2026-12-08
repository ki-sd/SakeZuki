package com.sakezuki.backend.security.oauth;

import com.sakezuki.backend.member.service.MemberService;
import com.sakezuki.backend.member.vo.SocialAccountVO;
import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.SignupPolicy;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Instant;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
@RequiredArgsConstructor
public class OAuth2LoginSuccessHandler implements AuthenticationSuccessHandler {
    private final MemberService mService;
    private final AuthProperties properties;
    private final SignupPolicy signupPolicy;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException, ServletException {
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        SecurityContextHolder.clearContext();
        SocialSignupDTO identity = authenticatedIdentity(authentication);
        if (identity == null) {
            response.sendRedirect(properties.getFrontendUrl() + "/login?error=oauth");
            return;
        }
        var provider = identity.getProvider();
        SocialAccountVO socialAccount = mService.findSocialAccount(provider, identity.getProviderUserId());
        if (socialAccount == null && !signupPolicy.socialEnabled(provider)) {
            response.sendRedirect(properties.getFrontendUrl() + "/login?error=signup-closed");
            return;
        }
        if (socialAccount == null && NaverOAuth.PROVIDER.equals(provider)) {
            if (!NaverOAuth.validPreviewEmail(identity.getEmail())) {
                response.sendRedirect(properties.getFrontendUrl() + "/login?error=naver-email");
                return;
            }
            if (mService.getLoginData(identity.getEmail()) != null) {
                response.sendRedirect(properties.getFrontendUrl() + "/login?error=account-conflict");
                return;
            }
        }
        var session = request.getSession(true);
        session.setMaxInactiveInterval((int) properties.getSocialExpiration().getSeconds());
        Instant expiry = Instant.now().plus(properties.getSocialExpiration());
        if(socialAccount==null){
            session.setAttribute(SocialLoginState.KEY, new SocialLoginState(identity, null, expiry));

            response.sendRedirect(properties.getFrontendUrl()+"/signup/social");
            return;
        }
        session.setAttribute(SocialLoginState.KEY, new SocialLoginState(null, socialAccount.getMemberNo(), expiry));
        response.sendRedirect(properties.getFrontendUrl()+"/oauth/callback");
    }

    private static SocialSignupDTO authenticatedIdentity(Authentication authentication) {
        if (!(authentication instanceof OAuth2AuthenticationToken token) || !token.isAuthenticated()) return null;
        OAuth2User principal = token.getPrincipal();
        if ("google".equals(token.getAuthorizedClientRegistrationId()) && principal instanceof OidcUser oidc
                && Boolean.TRUE.equals(oidc.getEmailVerified()) && oidc.getSubject() != null
                && !oidc.getSubject().isBlank() && oidc.getEmail() != null) {
            return new SocialSignupDTO("GOOGLE", oidc.getSubject(), oidc.getEmail(), oidc.getFullName());
        }
        if (NaverOAuth.REGISTRATION_ID.equals(token.getAuthorizedClientRegistrationId())
                && !(principal instanceof OidcUser) && NaverOAuth.validId(principal.getName())) {
            return new SocialSignupDTO(NaverOAuth.PROVIDER, principal.getName(),
                    principal.getAttribute("email"), principal.getAttribute("name"));
        }
        return null;
    }
}
