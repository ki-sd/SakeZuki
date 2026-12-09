package com.sakezuki.backend.security.oauth;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

@ConfigurationProperties("auth.naver")
public record NaverOAuth(String enabled, String clientId, String clientSecret, String redirectUri) {
    public static final String REGISTRATION_ID = "naver";
    public static final String PROVIDER = "NAVER";

    public boolean isAvailable() {
        if (!"true".equals(enabled) || !credential(clientId) || !credential(clientSecret) || redirectUri == null)
            return false;
        try {
            var uri = URI.create(redirectUri);
            boolean secure = "https".equalsIgnoreCase(uri.getScheme());
            boolean loopback = "http".equalsIgnoreCase(uri.getScheme())
                    && ("localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
            return (secure || loopback) && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && "/login/oauth2/code/naver".equals(uri.getRawPath())
                    && (uri.getPort() == -1 || uri.getPort() > 0 && uri.getPort() <= 65535);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean credential(String value) {
        return value != null && !value.isBlank()
                && value.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
    }

    public String contract() {
        if (!isAvailable()) return "off";
        // Identify the public registration and callback without publishing credential values.
        return UUID.nameUUIDFromBytes((clientId + "\n" + redirectUri).getBytes(StandardCharsets.UTF_8)).toString();
    }

    @Override
    public String toString() {
        return "NaverOAuth[available=" + isAvailable() + "]";
    }

    public ClientRegistration registration() {
        return ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(clientId).clientSecret(clientSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationUri("https://nid.naver.com/oauth2.0/authorize")
                .tokenUri("https://nid.naver.com/oauth2.0/token")
                .userInfoUri("https://openapi.naver.com/v1/nid/me")
                .userNameAttributeName("id").redirectUri(redirectUri).clientName("NAVER").build();
    }

    public static RestClientAuthorizationCodeTokenResponseClient tokenClient() {
        var client = new RestClientAuthorizationCodeTokenResponseClient();
        client.addParametersConverter(request -> {
            var parameters = new LinkedMultiValueMap<String, String>();
            parameters.set("state", request.getAuthorizationExchange().getAuthorizationRequest().getState());
            return parameters;
        });
        var converter = new OAuth2AccessTokenResponseHttpMessageConverter();
        var defaults = new org.springframework.security.oauth2.core.endpoint.DefaultMapOAuth2AccessTokenResponseConverter();
        converter.setAccessTokenResponseConverter(attributes -> {
            if (attributes.containsKey("error") || !(attributes.get("access_token") instanceof String token)
                    || !token.matches("[A-Za-z0-9._~+/=-]+")
                    || !(attributes.get("token_type") instanceof String type) || !"Bearer".equalsIgnoreCase(type)) {
                throw new OAuth2AuthenticationException("invalid_naver_token");
            }
            try {
                if (Long.parseLong(String.valueOf(attributes.get("expires_in"))) <= 0)
                    throw new OAuth2AuthenticationException("invalid_naver_token");
            } catch (NumberFormatException invalid) {
                throw new OAuth2AuthenticationException("invalid_naver_token");
            }
            return defaults.convert(attributes);
        });
        client.setRestClient(RestClient.builder().requestFactory(requestFactory())
                .configureMessageConverters(converters -> converters.addCustomConverter(converter))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler()).build());
        return client;
    }

    public static DefaultOAuth2UserService userService() {
        var users = new DefaultOAuth2UserService();
        var rest = new RestTemplate(requestFactory());
        rest.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        users.setRestOperations(rest);
        users.setAttributesConverter(request -> NaverOAuth::profile);
        return users;
    }

    static Map<String, Object> profile(Map<String, Object> attributes) {
        if (!"00".equals(attributes.get("resultcode")) || !(attributes.get("response") instanceof Map<?, ?> profile)
                || !(profile.get("id") instanceof String id) || !validId(id)) {
            throw new OAuth2AuthenticationException("invalid_naver_profile");
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("id", id);
        if (profile.get("email") instanceof String email && validPreviewEmail(email)) result.put("email", email);
        if (profile.get("name") instanceof String name && name.length() <= 50
                && name.codePoints().noneMatch(Character::isISOControl)) result.put("name", name);
        return result;
    }

    public static boolean validId(String id) {
        return id != null && !id.isBlank() && id.codePointCount(0, id.length()) <= 100
                && id.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
    }

    public static boolean validPreviewEmail(String email) {
        return email != null && email.length() <= 255
                && email.matches("[^@\\s\\p{Cc}]+@[^@\\s\\p{Cc}]+\\.[^@\\s\\p{Cc}]+");
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        var factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(java.net.HttpURLConnection connection, String method)
                    throws java.io.IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }
}
