package com.sakezuki.backend.config;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.account.AccountOAuth;
import com.sakezuki.backend.security.oauth.CustomOidcUserService;
import com.sakezuki.backend.security.oauth.DiscardOAuthAuthorizedClients;
import com.sakezuki.backend.security.oauth.NaverOAuth;
import com.sakezuki.backend.security.oauth.ProviderBoundOAuthRequests;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientPropertiesMapper;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import com.sakezuki.backend.security.oauth.OAuth2LoginSuccessHandler;
import com.sakezuki.backend.security.oauth.SharedOAuthRequests;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;

@Configuration
@EnableWebSecurity
@EnableScheduling
@EnableConfigurationProperties({AuthProperties.class, OAuth2ClientProperties.class, NaverOAuth.class})
public class SecurityConfig {
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(ClientRegistrationRepository.class)
    ClientRegistrationRepository registrations(OAuth2ClientProperties properties, NaverOAuth naver) {
        var registrations = new OAuth2ClientPropertiesMapper(properties).asClientRegistrations();
        if (naver.isAvailable()) registrations.put(NaverOAuth.REGISTRATION_ID, naver.registration());
        return new InMemoryClientRegistrationRepository(registrations.values().stream().toList());
    }

    @Bean
    @Order(1)
    public SecurityFilterChain oauthChain(HttpSecurity http, CustomOidcUserService users,
                                          OAuth2LoginSuccessHandler success, AuthProperties properties,
                                          ObjectProvider<SharedOAuthRequests> sharedRequests) throws Exception {
        http.securityMatcher("/oauth2/**", "/login/oauth2/**")
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                        .sessionFixation(fixation -> fixation.changeSessionId()))
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .oauth2Login(oauth -> {
                    var shared = sharedRequests.getIfAvailable();
                    var requests = new ProviderBoundOAuthRequests(shared != null ? shared
                            : new HttpSessionOAuth2AuthorizationRequestRepository());
                    oauth.authorizationEndpoint(authorization -> authorization.authorizationRequestRepository(requests));
                    configureProviders(oauth, users);
                    oauth.successHandler(success).failureHandler((request, response, error) -> {
                        var session = request.getSession(false);
                        if (session != null) session.invalidate();
                        response.sendRedirect(properties.getFrontendUrl() + "/login?error=oauth");
                    });
                });
        return http.build();
    }

    @Bean
    @Order(0)
    SecurityFilterChain accountCallback(HttpSecurity http, CustomOidcUserService users, AccountOAuth accountOAuth)
            throws Exception {
        http.securityMatcher(AccountOAuth.CALLBACK + "/*")
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .authorizeHttpRequests(auth -> auth.requestMatchers(org.springframework.http.HttpMethod.GET,
                        AccountOAuth.CALLBACK + "/*").permitAll().anyRequest().denyAll())
                .oauth2Login(oauth -> {
                    oauth.authorizationEndpoint(endpoint -> endpoint.authorizationRequestRepository(accountOAuth))
                            .redirectionEndpoint(endpoint -> endpoint.baseUri(AccountOAuth.CALLBACK + "/*"))
                            .successHandler(accountOAuth::success).failureHandler(accountOAuth::failure);
                    configureProviders(oauth, users);
                });
        return http.build();
    }

    private static void configureProviders(
            org.springframework.security.config.annotation.web.configurers.oauth2.client.OAuth2LoginConfigurer<HttpSecurity> oauth,
            CustomOidcUserService users) {
        var naverTokens = NaverOAuth.tokenClient();
        var googleTokens = new RestClientAuthorizationCodeTokenResponseClient();
        var naverUsers = NaverOAuth.userService();
        oauth.authorizedClientRepository(new DiscardOAuthAuthorizedClients())
                .tokenEndpoint(endpoint -> endpoint.accessTokenResponseClient(request ->
                        NaverOAuth.REGISTRATION_ID.equals(request.getClientRegistration().getRegistrationId())
                                ? naverTokens.getTokenResponse(request) : googleTokens.getTokenResponse(request)))
                .userInfoEndpoint(info -> info.oidcUserService(users).userService(request -> {
                    if (!NaverOAuth.REGISTRATION_ID.equals(request.getClientRegistration().getRegistrationId()))
                        throw new OAuth2AuthenticationException("invalid_provider");
                    return naverUsers.loadUser(request);
                }));
    }

    @Bean
    @Order(2)
    public SecurityFilterChain apiChain(HttpSecurity http, JwtAuthenticationConverter converter,
                                        com.sakezuki.backend.member.service.MemberService members, AuthProperties properties,
                                        com.sakezuki.backend.credit.CreditMapper credits) throws Exception {
        // The API authenticates each Bearer request independently. The implicit session strategy would
        // rotate an existing servlet session and clear its CSRF token on ordinary authenticated reads.
        http.sessionManagement(session -> session.requireExplicitAuthenticationStrategy(true))
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                // Only /api/auth uses ambient session/refresh cookies. Other writes require an explicit Bearer token.
                .csrf(csrf -> csrf.csrfTokenRepository(new HttpSessionCsrfTokenRepository())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .requireCsrfProtectionMatcher(new org.springframework.security.web.util.matcher.AndRequestMatcher(
                                org.springframework.security.web.csrf.CsrfFilter.DEFAULT_CSRF_MATCHER,
                                org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.withDefaults().matcher("/api/auth/**"))))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/examples/recommendations", "/api/examples/recommendations/*").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/images/sakes/*/*").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, AccountOAuth.BASE + "/oauth/start/*").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                AccountOAuth.BASE + "/withdrawal/receipt").permitAll()
                        .requestMatchers(AccountOAuth.BASE, AccountOAuth.BASE + "/**").hasAnyRole("USER", "ADMIN")
                        .requestMatchers("/api/auth/sessions", "/api/auth/sessions/**").hasAnyRole("USER", "ADMIN")
                        .requestMatchers("/api/auth/**", "/api/sake/**", "/api/health/ready", "/error").permitAll()
                        .requestMatchers("/api/recommend/**").hasAnyRole("USER", "ADMIN")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/user/**").hasAnyRole("USER", "ADMIN")
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> jsonError(response, 401, "로그인이 필요합니다."))
                        .accessDeniedHandler((request, response, error) -> jsonError(response, 403, "접근 권한이 없거나 보안 토큰이 만료되었습니다.")))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((request, response, error) -> jsonError(response, 401, "로그인이 만료되었습니다."))
                        .accessDeniedHandler((request, response, error) -> jsonError(response, 403, "접근 권한이 없습니다.")))
                .addFilterAfter(new com.sakezuki.backend.security.ActiveMemberFilter(members, properties, credits),
                        org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class)
                .logout(logout -> logout.disable());
        return http.build();
    }

    private static void jsonError(jakarta.servlet.http.HttpServletResponse response, int status, String message)
            throws java.io.IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }

    @Bean
    public PasswordEncoder passwordEncoder() { return newPasswordEncoder(); }

    public static PasswordEncoder newPasswordEncoder() { return new BCryptPasswordEncoder(); }
}
