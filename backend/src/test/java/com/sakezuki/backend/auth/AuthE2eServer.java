package com.sakezuki.backend.auth;

import com.sakezuki.backend.BackendApplication;
import com.sakezuki.backend.image.ImageStores;
import com.sakezuki.imagecore.ImageFailure;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Test-only server: refuses every DB except the disposable localhost:3308 database. */
public class AuthE2eServer {
    public static void main(String[] args) throws IOException, ImageFailure {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        boolean ops = args.length == 1 && args[0].equals("--operational");
        if (ops) {
            UgcOperationalProbe.requireUrl(url);
            System.setProperty("server.address", "127.0.0.1");
        } else if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:3308/sakezuki_auth_it(?:\\?.*)?"))
            throw new IllegalStateException("An isolated auth test database is required");
        byte[] key = new byte[32]; new SecureRandom().nextBytes(key);
        Map.ofEntries(
                Map.entry("spring.config.import", ""), Map.entry("server.port", ops ? "8314" : "8081"),
                Map.entry("spring.datasource.url", url),
                Map.entry("spring.datasource.username", "catalog_it_backend"),
                Map.entry("spring.flyway.enabled", "false"),
                Map.entry("spring.datasource.password", System.getenv("AUTH_TEST_CATALOG_BACKEND_PASSWORD")),
                Map.entry("spring.security.oauth2.client.registration.google.client-id", "e2e-test"),
                Map.entry("spring.security.oauth2.client.registration.google.client-secret", "e2e-test"),
                Map.entry("spring.security.oauth2.client.registration.google.redirect-uri", "http://localhost:3001/login/oauth2/code/google"),
                Map.entry("spring.ai.google.genai.api-key", "e2e-test"),
                Map.entry("auth.demo-login-enabled", Boolean.toString(!ops)),
                Map.entry("auth.frontend-url", "http://localhost:3001"),
                Map.entry("jwt.secret", Base64.getEncoder().encodeToString(key)),
                Map.entry("jwt.access-token-expiration", ops ? "30m" : "2s"),
                Map.entry("ugc.image-approval.enabled", ops ? System.getenv("OPS_WORKER") : "true"), Map.entry("ugc.image-approval.poll-ms", "250"),
                Map.entry("logging.level.com.zaxxer.hikari", "INFO"),
                Map.entry("IMG03C_PRIVATE_IMAGES_ENABLED", Boolean.toString(!ops))
        ).forEach(System::setProperty);
        if (!ops) Map.of(
                "auth.signup-mode", "LEGACY",
                "identity.terms-version", "browser-terms",
                "identity.privacy-version", "browser-privacy",
                "identity.terms-url", "/terms",
                "identity.privacy-url", "/privacy"
        ).forEach(System::setProperty);
        var application = ops
                ? new SpringApplication(BackendApplication.class, StagingFixture.class, UgcOperationalProbe.Fixtures.class)
                : new SpringApplication(BackendApplication.class, StagingFixture.class);
        var context = application.run();
        if (ops) {
            System.out.println("UGC_OPS_READY");
            return;
        }
        var db = context.getBean(JdbcTemplate.class);
        String email = System.getenv("AUTH_TEST_LOGIN_EMAIL");
        String password = System.getenv("AUTH_TEST_LOGIN_PASSWORD");
        db.update("INSERT INTO MEMBER(email,password,name,address1,phone) VALUES(?,?,?,?,?)", email,
                context.getBean(PasswordEncoder.class).encode(password), "E2E test", "Test address", "e2e-" + java.util.UUID.randomUUID().toString().substring(0, 12));
        Long no = db.queryForObject("SELECT no FROM MEMBER WHERE email=?", Long.class, email);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?, 'ROLE_USER')", no);
        // 브라우저 과금 검증에만 쓰는 합성 본인확인 결과다. 운영 JAR에는 이 진입점이 포함되지 않는다.
        long now=java.time.Instant.now().getEpochSecond();
        db.update("INSERT INTO MEMBER_VERIFICATION VALUES(?,'e2e','e2e',?,?,TRUE)",no,now,now);
        db.update("INSERT INTO CREDIT_ACCOUNT VALUES(?,10)",no);
        db.update("INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch) VALUES(?,'INITIAL','GRANT',10,10,?)",no,now);
        var sakeNos=db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3",Long.class);
        String food="E2E pairing "+java.util.UUID.randomUUID();
        for(Long sake:sakeNos)db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)",food,sake,"E2E 당시 추천 이유");
        for (long sake : new long[]{4, 3, 5}) {
            db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)",
                    "격리 비교 생선구이", sake, "비교용 사케 추천 이유");
        }
        for (String dish : java.util.List.of("고등어 소금구이", "버섯구이", "두부구이")) {
            db.update("INSERT INTO RECOMMEND_FOOD(sake_no,name,reason) VALUES(?,?,?)", 4L, dish, "비교용 음식 추천 이유");
        }
        for (String submission : java.util.List.of("e2e00000-0000-4000-8000-000000000001","e2e00000-0000-4000-8000-000000000003")) {
            db.update("""
                    INSERT INTO CATALOG_SUBMISSION(id,owner_no,status,version,creation_key,payload_hash)
                    VALUES (?,?,'NEEDS_REVISION',1,?,REPEAT('0',64))
                    """,submission,no,submission);
            db.update("""
                    INSERT INTO SUBMISSION_REVISION(submission_id,revision_no,author_no,author_role,revision_kind,payload)
                    VALUES (?,1,?,'MEMBER','INITIAL',
                        '{"sake":{"ja":"合成酒","ko":"보완할 사케"},"brewery":{"existingNo":1}}')
                    """,submission,no);
            db.update("UPDATE CATALOG_SUBMISSION SET current_revision_no=1 WHERE id=?",submission);
            db.update("""
                    INSERT INTO SUBMISSION_EVENT(submission_id,revision_no,actor_no,actor_role,previous_status,next_status,reason)
                    VALUES (?,1,?,'ADMIN','PENDING','NEEDS_REVISION','사케 이름을 확인해 주세요.')
                    """,submission,no);
        }
        String second = System.getenv("AUTH_TEST_SECOND_EMAIL");
        db.update("INSERT INTO MEMBER(email,password,name,address1,phone) VALUES(?,?,?,?,?)", second,
                context.getBean(PasswordEncoder.class).encode(System.getenv("AUTH_TEST_SECOND_PASSWORD")),
                "E2E second member","Test address","e2e-"+java.util.UUID.randomUUID().toString().substring(0,12));
        Long secondNo = db.queryForObject("SELECT no FROM MEMBER WHERE email=?",Long.class,second);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_USER')",secondNo);
        db.update("INSERT INTO MEMBER_VERIFICATION VALUES(?,'e2e','e2e-second',?,?,TRUE)",secondNo,now,now);
        db.update("INSERT INTO CREDIT_ACCOUNT VALUES(?,10)",secondNo);
        for (String label : java.util.List.of("ADMIN", "OTHER_ADMIN")) {
            String adminEmail = System.getenv("AUTH_TEST_" + label + "_EMAIL");
            db.update("INSERT INTO MEMBER(email,password,name,address1,phone) VALUES(?,?,?,?,?)", adminEmail,
                    context.getBean(PasswordEncoder.class).encode(System.getenv("AUTH_TEST_" + label + "_PASSWORD")),
                    "E2E test administrator","Test address","e2e-" + java.util.UUID.randomUUID().toString().substring(0,12));
            Long admin = db.queryForObject("SELECT no FROM MEMBER WHERE email=?",Long.class,adminEmail);
            db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_ADMIN')", admin);
        }
        var fixtureDb = new JdbcTemplate(new DriverManagerDataSource(
                url, System.getenv("AUTH_TEST_DB_USER"), System.getenv("AUTH_TEST_DB_PASSWORD")));
        CatalogImageListFixture.seed(fixtureDb, context.getBean(ImageStores.class), no);
        System.out.println("AUTH_E2E_FOOD="+food);
        System.out.println("AUTH_E2E_READY");
    }
    record DeliveryFailures(Set<UUID> assets) {
        boolean contains(ImageStorage.ObjectKey key) {
            String[] segments = key.value().split("/", 3);
            return segments[0].equals("asset") && segments.length == 3 && assets.contains(UUID.fromString(segments[1]));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StagingFixture {
        @Bean
        DeliveryFailures deliveryFailure() { return new DeliveryFailures(ConcurrentHashMap.newKeySet()); }

        @Bean
        AdminFixture adminFixture(JdbcTemplate db, DeliveryFailures deliveryFailure) {
            return new AdminFixture(db, deliveryFailure);
        }

        @Bean @Primary
        ImageStores e2eImageStores(DeliveryFailures failure) {
            String root = System.getenv("OPS_FIXTURE_DIR");
            boolean persistent = "8314".equals(System.getProperty("server.port"));
            var staging = persistent ? UgcOperationalProbe.store(java.nio.file.Path.of(root, "staging"), key -> false)
                    : store(key -> false, false);
            var delivery = persistent ? UgcOperationalProbe.store(java.nio.file.Path.of(root, "delivery"), failure::contains)
                    : store(failure::contains, true);
            var privateDelivery = persistent ? delivery : store(key -> false, true);
            return area -> Optional.of(switch (area) {
                case STAGING -> staging;
                case DELIVERY -> delivery;
                case PRIVATE_DELIVERY -> privateDelivery;
            });
        }

        private static ImageStorage.Readable store(Predicate<ImageStorage.ObjectKey> failWrites, boolean delivery) {
            var objects = new ConcurrentHashMap<String, ImageStorage.Payload>();
            return new ImageStorage.Readable() {
                @Override public boolean createIfAbsent(ObjectKey key, String mime, String hash, byte[] bytes) throws java.io.IOException {
                    if (failWrites.test(key)) throw new java.io.IOException("synthetic delivery write failure");
                    return objects.putIfAbsent(key.value(),new Payload(mime,CACHE_CONTROL,hash,bytes.clone()))==null;
                }

                @Override public Optional<ObjectInfo> read(ObjectKey key,int max) throws java.io.IOException {
                    return readPayload(key,max).map(value -> new ObjectInfo(value.contentType(),value.cacheControl(),
                            value.declaredSha256(),ImageTransform.sha256(value.bytes()),value.bytes().length));
                }

                @Override public Optional<Payload> readPayload(ObjectKey key,int max) throws java.io.IOException {
                    if (delivery) CatalogImageListFixture.delay(key);
                    var value = objects.get(key.value());
                    if (value==null) return Optional.empty();
                    if (value.bytes().length>max) throw new ReadLimitExceeded();
                    return Optional.of(new Payload(value.contentType(),value.cacheControl(),value.declaredSha256(),value.bytes().clone()));
                }
            };
        }
    }

    @TestComponent
    @RestController
    static class AdminFixture {
        private final JdbcTemplate db;
        private final DeliveryFailures deliveryFailure;

        AdminFixture(JdbcTemplate db, DeliveryFailures deliveryFailure) {
            this.db = db;
            this.deliveryFailure = deliveryFailure;
        }

        @PostMapping("/api/admin/e2e-delivery")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        void failDelivery(@RequestParam(required=false) String asset, @RequestParam(required=false) String fail) {
            if (asset == null || !("true".equals(fail) || "false".equals(fail))) {
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            UUID id;
            try {
                id = UUID.fromString(asset);
                if (!id.toString().equalsIgnoreCase(asset)) throw new IllegalArgumentException();
            } catch (IllegalArgumentException invalid) {
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            if ("true".equals(fail)) deliveryFailure.assets().add(id);
            else deliveryFailure.assets().remove(id);
        }

        @PostMapping("/api/admin/e2e-restore-admin")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        void restoreFixtureAdmin() {
            db.update("""
                    INSERT INTO MEMBER_AUTHORITY(member_no,authority)
                    SELECT no,'ROLE_ADMIN' FROM MEMBER WHERE email=?
                    """,System.getenv("AUTH_TEST_ADMIN_EMAIL"));
        }

        @PostMapping("/api/admin/e2e-revoke")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        void revoke(@AuthenticationPrincipal Jwt jwt) {
            db.update("DELETE FROM MEMBER_AUTHORITY WHERE authority='ROLE_ADMIN' AND member_no=?",
                    Long.parseLong(jwt.getSubject()));
        }
    }
}
