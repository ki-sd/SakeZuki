package com.sakezuki.backend.auth;

import com.sakezuki.backend.auth.service.RefreshTokenService;
import com.sakezuki.backend.auth.service.InvalidRefreshTokenException;
import com.sakezuki.backend.auth.service.AuthService;
import com.sakezuki.backend.auth.dto.SocialSignupRequestDTO;
import com.sakezuki.backend.member.service.MemberService;
import com.sakezuki.backend.recommend.dto.SakeRecommendCondition;
import com.sakezuki.backend.recommend.mapper.RecommendMapper;
import com.sakezuki.backend.sake.mapper.SakeMapper;
import com.sakezuki.backend.security.CustomUserDetails;
import com.sakezuki.backend.security.jwt.*;
import com.sakezuki.backend.security.oauth.SocialSignupDTO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
@EnabledIfEnvironmentVariable(named = "AUTH_TEST_JDBC_URL", matches = "jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=", "spring.security.oauth2.client.registration.google.client-id=integration-test",
        "spring.security.oauth2.client.registration.google.client-secret=integration-test",
        "spring.ai.google.genai.api-key=integration-test", "logging.level.com.zaxxer.hikari=INFO",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        ,"auth.signup-mode=LEGACY", "identity.terms-version=test-v1", "identity.privacy-version=test-v1", "identity.terms-url=/terms", "identity.privacy-url=/privacy"
})
class AuthMySqlIntegrationTests {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("AUTH_TEST_JDBC_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("AUTH_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("AUTH_TEST_DB_PASSWORD"));
    }
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired PasswordEncoder passwords;
    @Autowired RefreshTokenService refresh;
    @Autowired AuthService auth;
    @Autowired MemberService members;
    @Autowired JwtTokenProvider jwt;
    @Autowired com.sakezuki.backend.auth.service.RefreshTokenService sessions;
    @Autowired JwtProperties jwtProperties;
    @Autowired com.sakezuki.backend.identity.IdentityProperties identityPolicy;
    @Autowired AuthProperties authPolicy;
    private final ObjectMapper json = new ObjectMapper();
    private Long memberNo;
    private String email;
    private SocialSignupRequestDTO signup() {
        var dto = new SocialSignupRequestDTO();
        dto.setName("가입 테스트");
        dto.setTermsVersion("test-v1");
        dto.setPrivacyVersion("test-v1");
        dto.setTermsAccepted(true);
        dto.setPrivacyAccepted(true);
        return dto;
    }

    @BeforeEach void fixture() {
        String id = UUID.randomUUID().toString();
        email = id + "@example.invalid";
        db.update("INSERT INTO MEMBER(email,password,name,address1,phone) VALUES(?,?,?,?,?)",
                email, passwords.encode("Integration-password-42!"), "통합테스트", "테스트 주소", id.substring(0, 20));
        memberNo = db.queryForObject("SELECT no FROM MEMBER WHERE email=?", Long.class, email);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?, 'ROLE_USER')", memberNo);
    }
    @Autowired SakeMapper catalog;
    @Autowired RecommendMapper recommendations;

    @Test
    @Transactional
    void sourceLessSakeParticipatesInSearchDetailAndRecommendationCandidates() {
        db.update("INSERT INTO BREWERY(name_ja, name_ko) VALUES('架空蔵', '합성 양조장')");
        Long brewery = db.queryForObject("SELECT no FROM BREWERY WHERE name_ja='架空蔵'", Long.class);
        db.update("INSERT INTO BRAND(brewery_no, name_ja) VALUES(?, '架空銘柄')", brewery);
        Long brand = db.queryForObject("SELECT no FROM BRAND WHERE name_ja='架空銘柄'", Long.class);
        db.update("""
                INSERT INTO SAKE(brewery_no, brand_no, name_ja, name_ko, sake_type, image_url)
                VALUES(?, ?, '架空酒', '합성카탈로그외부ID없음', '合成特定名称', 'https://example.invalid/fixture.png')
                """, brewery, brand);
        Long no = db.queryForObject("SELECT no FROM SAKE WHERE name_ja='架空酒'", Long.class);
        db.update("INSERT INTO SAKE_SOURCE(sake_no, source_system) VALUES(?, 'USER_SUBMISSION')", no);
        db.update("INSERT INTO SAKE_RECOMMEND_PROFILE(sake_no) VALUES(?)", no);

        assertEquals(no, catalog.searchSakeData("합성카탈로그외부ID없음").getFirst().getNo());
        assertEquals(no, catalog.getSakeList(Map.of("fd", "합성카탈로그외부ID없음", "start", 0)).getFirst().getNo());
        var detail = catalog.getSakeDetail(no);
        assertEquals("https://example.invalid/fixture.png", detail.getImageUrl());
        assertEquals("架空銘柄", detail.getBrand().getNameJa());
        assertEquals("架空蔵", detail.getBrewery().getNameJa());
        assertNull(detail.getSakeMeterValue());
        var condition = new SakeRecommendCondition();
        condition.setSakeTypes(List.of("合成特定名称"));
        // A fully specified recommendation query, while the product profile stays unknown.
        condition.setSakeMeterMin(999.0);
        condition.setSakeMeterMax(999.0);
        condition.setAcidityMin(999.0);
        condition.setAcidityMax(999.0);
        condition.setPolishingRatioMin(999.0);
        condition.setPolishingRatioMax(999.0);
        assertTrue(recommendations.getSakeRecommendCandidates(condition).stream().anyMatch(item -> no.equals(item.getNo())));
    }

    private class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10)).cookieHandler(cookies).followRedirects(HttpClient.Redirect.NEVER).build();
        HttpResponse<String> get(String path, String bearer) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(15));
            if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
            return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> post(String path, String body, boolean csrf) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json");
            if (csrf) {
                var csrfResponse = get("/api/auth/csrf", null);
                assertEquals(200, csrfResponse.statusCode(), "CSRF endpoint status");
                JsonNode token = json.readTree(csrfResponse.body());
                builder.header(token.get("headerName").asString(), token.get("token").asString());
            }
            return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> login(String password) throws Exception {
            return post("/api/auth/login", json.writeValueAsString(Map.of("email", email, "password", password)), true);
        }
        String refreshCookie() { return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("sakezuki_refresh")).findFirst().orElseThrow().getValue(); }
    }

    @Test void emailSignupUsesCsrfCreatesOnlyOneGrantAndDoesNotLinkGoogle() throws Exception {
        String address = UUID.randomUUID() + "@example.invalid";
        String password = "Signup-password-47!";
        var body = json.writeValueAsString(Map.of("email", address, "name", "이메일 가입", "password", password,
                "passwordConfirmation", password, "termsVersion", "test-v1", "privacyVersion", "test-v1",
                "termsAccepted", true, "privacyAccepted", true));
        var browser = new Browser();
        assertEquals(403, browser.post("/api/auth/signup", body, false).statusCode());
        var signed = browser.post("/api/auth/signup", body, true);
        assertEquals(200, signed.statusCode());
        String bearer = json.readTree(signed.body()).path("accessToken").asString();
        long no = members.getLoginData(address).getNo();
        assertTrue(passwords.matches(password, members.getLoginData(no).getPassword()));
        assertEquals(10, json.readTree(browser.get("/api/user/account", bearer).body()).path("balance").asInt());
        assertEquals(409, browser.post("/api/auth/signup", body, true).statusCode());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?", Integer.class, no));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE member_no=?", Integer.class, no));
        assertEquals(409, assertThrows(ResponseStatusException.class, () ->
                auth.socialSignup(new SocialSignupDTO("GOOGLE", UUID.randomUUID().toString(), address, "Google"), signup()))
                .getStatusCode().value());
        assertEquals(200, new Browser().post("/api/auth/login",
                json.writeValueAsString(Map.of("email", address, "password", password)), true).statusCode());
    }

    @Test void demoLoginIsIndependentPerBrowserAndDisablesExistingSessions() throws Exception {
        var first = new Browser();
        var second = new Browser();
        assertEquals(404, first.post("/api/auth/demo", "{}", true).statusCode());
        authPolicy.setDemoLoginEnabled(true);
        try {
            assertEquals(403, first.post("/api/auth/demo", "{}", false).statusCode());
            var firstLogin = first.post("/api/auth/demo", "{}", true);
            var secondLogin = second.post("/api/auth/demo", "{}", true);
            assertEquals(200, firstLogin.statusCode());
            assertEquals(200, secondLogin.statusCode());
            assertNotEquals(first.refreshCookie(), second.refreshCookie());
            var a = json.readTree(firstLogin.body()).path("accessToken").asString();
            var b = json.readTree(secondLogin.body()).path("accessToken").asString();
            assertNotEquals(json.readTree(first.get("/api/user/me", a).body()).path("memberNo").asLong(),
                    json.readTree(second.get("/api/user/me", b).body()).path("memberNo").asLong());
            assertTrue(json.readTree(first.get("/api/user/account", a).body()).path("demo").asBoolean());
            assertEquals(403, first.get("/api/admin/integration-probe", a).statusCode());
            authPolicy.setDemoLoginEnabled(false);
            assertEquals(401, first.get("/api/user/account", a).statusCode());
            assertEquals(401, first.post("/api/auth/refresh", "{}", true).statusCode());
        } finally {
            authPolicy.setDemoLoginEnabled(false);
        }
    }

    @Test void flywayAuthHistoryAndActualTablesAreValid() {
        assertEquals(33, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='20' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='4' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='23' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='25' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='26' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='27' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='29' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='30' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='32' AND success=1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='33' AND success=1", Integer.class));
        assertNotNull(db.queryForList("SELECT request_id,expires_at_epoch,metrics FROM RECOMMEND_OBSERVATION LIMIT 0"));
        assertNotNull(db.queryForList("SELECT sake_no,actor_no,changes FROM SAKE_CHANGE_HISTORY LIMIT 0"));
        assertNotNull(db.queryForList("SELECT id,state,generation FROM SAKE_IMAGE_CHANGE_JOB LIMIT 0"));
        assertNotNull(db.queryForList("SELECT food_key,generation,payload FROM RECOMMEND_CANDIDATE_EVALUATION LIMIT 0"));
        assertNotNull(db.queryForList("SELECT cleanup_status,receipt_expires_epoch FROM MEMBER_WITHDRAWAL LIMIT 0"));
        assertNotNull(db.queryForList("SELECT token_hash,provider_key,consumed_epoch FROM ONBOARDING_VERIFICATION_ATTEMPT LIMIT 0"));
        assertNotNull(db.queryForList("SELECT token_hash,family_id,used FROM AUTH_REFRESH_TOKEN LIMIT 1"));
    }

    @Test void emailLoginCsrfCookiesRotationReplayAndLogoutOverRealHttp() throws Exception {
        var browser = new Browser();
        assertEquals(403, browser.post("/api/auth/login", "{}", false).statusCode());
        assertEquals(401, browser.login("wrong-password").statusCode());
        var login = browser.login("Integration-password-42!");
        assertEquals(200, login.statusCode());
        assertFalse(json.readTree(login.body()).has("refreshToken"));
        String access = json.readTree(login.body()).get("accessToken").asString();
        assertEquals(200, browser.get("/api/user/me", access).statusCode());
        assertEquals(401, browser.get("/api/user/me", null).statusCode());
        assertEquals(403, browser.get("/api/admin/integration-probe", access).statusCode());
        String old = browser.refreshCookie();
        assertTrue(login.headers().allValues("set-cookie").stream().anyMatch(c -> c.contains("HttpOnly") && c.contains("SameSite=Lax") && c.contains("Path=/api/auth")));
        assertEquals(403, browser.post("/api/auth/refresh", "{}", false).statusCode());
        assertEquals(200, browser.post("/api/auth/refresh", "{}", true).statusCode());
        String rotated = browser.refreshCookie(); assertNotEquals(old, rotated);
        assertThrows(InvalidRefreshTokenException.class, () -> refresh.rotate(old));
        assertThrows(InvalidRefreshTokenException.class, () -> refresh.rotate(rotated));
        assertEquals(200, browser.login("Integration-password-42!").statusCode());
        String beforeLogout = browser.refreshCookie();
        assertEquals(204, browser.post("/api/auth/logout", "{}", true).statusCode());
        assertThrows(InvalidRefreshTokenException.class, () -> refresh.rotate(beforeLogout));
    }

    @Test void refreshMapperUsesHashedTokensAndRejectsExpiredFamily() throws Exception {
        var issued = refresh.issue(memberNo);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(issued.rawToken().getBytes(StandardCharsets.US_ASCII)));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM AUTH_REFRESH_TOKEN WHERE token_hash=?", Integer.class, hash));
        db.update("UPDATE AUTH_TOKEN_FAMILY SET expires_at_epoch=0 WHERE member_no=?", memberNo);
        assertThrows(InvalidRefreshTokenException.class, () -> refresh.rotate(issued.rawToken()));
    }

    @Test void concurrentRotationCommitsReplayRevocationUnderMySqlRepeatableRead() throws Exception {
        assertEquals("REPEATABLE-READ", db.queryForObject("SELECT @@transaction_isolation", String.class));
        String raw = refresh.issue(memberNo).rawToken();
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<String> operation = () -> {
                gate.await();
                try { return refresh.rotate(raw).rawToken(); }
                catch (InvalidRefreshTokenException e) { return "rejected"; }
            };
            var first = pool.submit(operation); var second = pool.submit(operation); gate.countDown();
            String a = first.get(15, TimeUnit.SECONDS), b = second.get(15, TimeUnit.SECONDS);
            assertNotEquals(a.equals("rejected"), b.equals("rejected"));
            assertThrows(InvalidRefreshTokenException.class, () -> refresh.rotate(a.equals("rejected") ? b : a));
            assertEquals(true, db.queryForObject("SELECT revoked FROM AUTH_TOKEN_FAMILY WHERE member_no=?", Boolean.class, memberNo));
        }
    }

    @Test void socialSignupAndExistingIdentityUseRealMapperAndRejectDuplicates() {
        String unique = UUID.randomUUID().toString();
        var identity = new SocialSignupDTO("GOOGLE", unique, unique + "@example.invalid", "소셜테스트");
        var dto = signup();
        dto.setName("  직접 입력한 이름  ");
        var result = auth.socialSignup(identity, dto);
        assertNotNull(result.getAccessToken());
        var social = members.findSocialAccount("GOOGLE", unique); assertNotNull(social);
        assertNull(members.getLoginData(social.getMemberNo()).getPassword());
        assertTrue(members.getLoginData(social.getMemberNo()).getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_USER")));
        long no = social.getMemberNo();
        var member = members.getLoginData(no);
        assertEquals("직접 입력한 이름", member.getName());
        assertEquals("ACTIVE", member.getStatus());
        assertNull(member.getAddress1());
        assertNull(member.getAddress2());
        assertNull(member.getPhone());
        assertEquals(1, db.queryForObject("""
                SELECT COUNT(*) FROM MEMBER_VERIFICATION WHERE member_no=?
                AND terms_version='test-v1' AND privacy_version='test-v1' AND consented_at_epoch>0
                AND verified_at_epoch IS NULL AND adult=FALSE
                """, Integer.class, no));
        assertEquals(10L, db.queryForObject("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=?", Long.class, no));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=? AND reference_id='INITIAL' AND kind='GRANT'", Integer.class, no));
        for (String table : List.of("IDENTITY_CLAIM", "IDENTITY_CHALLENGE"))
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE member_no=?", Integer.class, no));
        assertNotNull(auth.socialLogin(social.getMemberNo(), social.getNo()).getAccessToken());
        assertThrows(ResponseStatusException.class, () -> auth.socialSignup(identity, dto));
        var sameEmail = new SocialSignupDTO("GOOGLE", "other-" + unique, email, "소셜테스트");
        assertThrows(ResponseStatusException.class, () -> auth.socialSignup(sameEmail, dto));
    }

    @Test void socialSignupStoresOnlyNormalizedUnverifiedPhoneWhenProvided() {
        String id = UUID.randomUUID().toString();
        String number = "010" + String.format("%08d", Math.abs(id.hashCode() % 100000000));
        var dto = signup();
        dto.setPhone(number.substring(0, 3) + "-" + number.substring(3, 7) + "-" + number.substring(7));
        auth.socialSignup(new SocialSignupDTO("GOOGLE", id, id + "@example.invalid", "Google 이름"), dto);
        long no = members.findSocialAccount("GOOGLE", id).getMemberNo();
        assertEquals(number, members.getLoginData(no).getPhone());
        assertNull(db.queryForObject("SELECT phone_verified_at FROM MEMBER WHERE no=?", java.sql.Timestamp.class, no));
    }

    @Test void rejectsInvalidNamePhoneMissingConsentAndUnconfiguredPolicyBeforeWrites() {
        String id = UUID.randomUUID().toString();
        var identity = new SocialSignupDTO("GOOGLE", id, id + "@example.invalid", "Google 이름");
        var dto = signup();
        dto.setName(" ");
        assertThrows(IllegalArgumentException.class, () -> auth.socialSignup(identity, dto));
        dto.setName("테스트");
        dto.setPhone("010-invalid");
        assertThrows(IllegalArgumentException.class, () -> auth.socialSignup(identity, dto));
        dto.setPhone(null);
        dto.setTermsAccepted(false);
        assertThrows(IllegalArgumentException.class, () -> auth.socialSignup(identity, dto));
        dto.setTermsAccepted(true);
        dto.setPrivacyAccepted(false);
        assertThrows(IllegalArgumentException.class, () -> auth.socialSignup(identity, dto));
        dto.setPrivacyAccepted(true);
        dto.setPrivacyVersion("old");
        assertThrows(IllegalArgumentException.class, () -> auth.socialSignup(identity, dto));
        dto.setPrivacyVersion("test-v1");
        String previous = identityPolicy.getTermsUrl();
        try {
            identityPolicy.setTermsUrl("");
            var unavailable = assertThrows(ResponseStatusException.class, () -> auth.socialSignup(identity, dto));
            assertEquals(503, unavailable.getStatusCode().value());
        } finally {
            identityPolicy.setTermsUrl(previous);
        }
        assertNull(members.findSocialAccount("GOOGLE", id));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM MEMBER WHERE email=?", Integer.class, identity.getEmail()));
    }

    @Test void socialSignupRollsBackMemberAndAuthorityWhenPhoneCollides() {
        var dto = signup(); dto.setPhone(String.format("%011d", Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100000000000L)));
        db.update("UPDATE MEMBER SET phone=? WHERE no=?", dto.getPhone(), memberNo);
        String candidate = UUID.randomUUID() + "@example.invalid";
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> auth.socialSignup(new SocialSignupDTO("GOOGLE", UUID.randomUUID().toString(), candidate, "테스트"), dto));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM MEMBER WHERE email=?", Integer.class, candidate));
    }

    @Test void concurrentSocialSignupCreatesOnlyOneCompleteMember() throws Exception {
        String id = UUID.randomUUID().toString();
        var info = new SocialSignupDTO("GOOGLE", id, id + "@example.invalid", "Concurrent signup");
        var details = signup();
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> signup = () -> {
                gate.await();
                try { auth.socialSignup(info, details); return true; }
                catch (ResponseStatusException | org.springframework.dao.DataIntegrityViolationException e) { return false; }
            };
            var a = pool.submit(signup); var b = pool.submit(signup); gate.countDown();
            assertNotEquals(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
        Long no = db.queryForObject("SELECT no FROM MEMBER WHERE email=?", Long.class, info.getEmail());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id=?", Integer.class, id));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM MEMBER_AUTHORITY WHERE member_no=?", Integer.class, no));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM MEMBER_GRADE WHERE member_no=?", Integer.class, no));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM AUTH_TOKEN_FAMILY WHERE member_no=?", Integer.class, no));
    }

    @Test void expiredAccessAndRoleBoundariesAreEnforcedByActualServer() throws Exception {
        Duration before = jwtProperties.getAccessTokenExpiration();
        String expired;
        // Short positive lifetime with an old issued-at is covered by a signed fixture below.
        var encoder = org.springframework.security.oauth2.jwt.NimbusJwtEncoder.withSecretKey(
                new javax.crypto.spec.SecretKeySpec(Base64.getDecoder().decode(jwtProperties.getSecret()), "HmacSHA256")).build();
        var now = java.time.Instant.now();
        var claims = org.springframework.security.oauth2.jwt.JwtClaimsSet.builder().issuer(jwtProperties.getIssuer()).subject(memberNo.toString())
                .issuedAt(now.minusSeconds(600)).expiresAt(now.minusSeconds(300)).claim("roles", List.of("ROLE_USER")).build();
        expired = encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
                org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256).build(), claims)).getTokenValue();
        var browser = new Browser(); assertEquals(401, browser.get("/api/user/me", expired).statusCode());
        assertEquals(before, jwtProperties.getAccessTokenExpiration());
        var legacy = jwt.createAccessToken(new CustomUserDetails(memberNo, email, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        assertEquals(401, browser.get("/api/user/me", legacy).statusCode());
        String admin = jwt.createAccessToken(new CustomUserDetails(memberNo, email, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))),
                sessions.issue(memberNo).familyId());
        assertEquals(200, browser.get("/api/user/me", admin).statusCode());
    }

    @Test void publicSakeReadsAndRecommendValidationRemainReachable() throws Exception {
        var browser = new Browser();
        var list = browser.get("/api/sake/list", null); assertEquals(200, list.statusCode());
        JsonNode items = json.readTree(list.body()).get("list"); assertFalse(items.isEmpty());
        assertEquals(200, browser.get("/api/sake/" + items.get(0).get("no").asLong(), null).statusCode());
        assertEquals(401, browser.post("/api/recommend/sake", "{\"food\":\" \"}", false).statusCode());
    }

    @Test void corsUsesConfiguredFrontendOriginAndRejectsOtherSites() throws Exception {
        var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        for (String origin : List.of("http://localhost:3000", "https://untrusted.example.invalid")) {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sake/list"))
                    .header("Origin", origin).GET().build();
            assertEquals(origin.equals("http://localhost:3000") ? 200 : 403,
                    client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test void cachedRecommendationsInBothDirectionsUseRealDatabaseWithoutExternalAi() throws Exception {
        var sakeNos = db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3", Long.class);
        String food = "Integration-food-" + UUID.randomUUID();
        // 테스트 DB를 재사용해도 기존 캐시를 더하지 않고 새 테스트 제품의 캐시만 만든다.
        Long source=sakeNos.getFirst();
        String sourceId=UUID.randomUUID().toString();
        db.update("INSERT INTO SAKE(source_id,brewery_no,name_ja) SELECT ?,brewery_no,? FROM SAKE WHERE no=?",Math.abs(UUID.randomUUID().getLeastSignificantBits()),sourceId,source);
        Long foodSake=db.queryForObject("SELECT no FROM SAKE WHERE name_ja=?",Long.class,sourceId);
        for (int i = 0; i < 3; i++) {
            db.update("INSERT INTO RECOMMEND_FOOD(sake_no,name,reason) VALUES(?,?,?)", foodSake, "Food " + i, "Test reason");
            db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)", food, sakeNos.get(i), "Test reason");
        }
        var browser = new Browser();
        // 공용 캐시 서비스는 그대로 유지하지만 공개 HTTP 추천은 이제 인증·크레딧 경계를 거친다.
        var recommendations = contextRecommendations();
        assertEquals(3, recommendations.foodRecommendList(foodSake).getRecommends().size());
        assertEquals(3, recommendations.sakeRecommendList(food).getRecommendations().size());
    }
    @Autowired com.sakezuki.backend.recommend.service.RecommendService recommendationService;
    private com.sakezuki.backend.recommend.service.RecommendService contextRecommendations() { return recommendationService; }
}
