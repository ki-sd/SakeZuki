package com.sakezuki.backend.security.oauth;

import com.sakezuki.backend.member.service.MemberService;
import com.sakezuki.backend.member.vo.SocialAccountVO;
import com.sakezuki.backend.auth.AuthProperties;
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
    private final com.sakezuki.backend.auth.SignupPolicy signupPolicy;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException, ServletException {
        OAuth2AuthenticationToken oauthToken=(OAuth2AuthenticationToken) authentication;
        OidcUser oidcUser=(OidcUser) oauthToken.getPrincipal();

        String provider=oauthToken.getAuthorizedClientRegistrationId().toUpperCase(java.util.Locale.ROOT);
        String providerUserId=oidcUser.getSubject();

        SocialAccountVO socialAccount=mService.findSocialAccount(provider,providerUserId);
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        SecurityContextHolder.clearContext();
        if (socialAccount == null && !signupPolicy.socialEnabled(provider)) {
            response.sendRedirect(properties.getFrontendUrl() + "/login?error=signup-closed");
            return;
        }
        var session = request.getSession(true);
        session.setMaxInactiveInterval((int) properties.getSocialExpiration().getSeconds());
        Instant expiry = Instant.now().plus(properties.getSocialExpiration());
        if(socialAccount==null){
            SocialSignupDTO signupInfo=new SocialSignupDTO(
                    provider,
                    providerUserId,
                    oidcUser.getEmail(),
                    oidcUser.getFullName()
            );
            session.setAttribute(SocialLoginState.KEY, new SocialLoginState(signupInfo, null, expiry));

            response.sendRedirect(properties.getFrontendUrl()+"/signup/social");
            return;
        }
        session.setAttribute(SocialLoginState.KEY, new SocialLoginState(null, socialAccount.getMemberNo(), expiry));
        response.sendRedirect(properties.getFrontendUrl()+"/oauth/callback");
    }
}
