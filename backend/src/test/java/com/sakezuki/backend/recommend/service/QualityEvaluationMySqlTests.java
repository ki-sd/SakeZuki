package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.auth.service.RefreshTokenService;
import com.sakezuki.backend.credit.CreditMapper;
import com.sakezuki.backend.credit.CreditTransactions;
import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.*;
import com.sakezuki.backend.recommend.mapper.RecommendMapper;
import com.sakezuki.backend.security.CustomUserDetails;
import com.sakezuki.backend.security.jwt.JwtTokenProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.invocation.InvocationOnMock;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;

import static com.sakezuki.backend.recommend.service.EvaluationTransport.BUDGET;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

@Tag("recommend-quality")
@EnabledIfEnvironmentVariable(named = "QUALITY_RUN_ID", matches = "[0-9a-f-]{36}")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=", "server.address=127.0.0.1", "spring.ai.model.chat=none",
        "spring.security.oauth2.client.registration.google.client-id=loopback-fixture",
        "spring.security.oauth2.client.registration.google.client-secret=loopback-fixture",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "recommend.personalization.enabled=true", "recommend.candidates.enabled=true",
        "logging.level.org.springframework.ai=OFF", "logging.level.com.google.genai=OFF",
        "logging.level.okhttp3=OFF", "logging.level.com.sakezuki.backend.recommend=OFF"
})
class QualityEvaluationMySqlTests {
    private static final Map<String, String> CATALOG_FIELDS = Map.of("no", "no", "nameKo", "name", "sakeType", "type",
            "sakeMeterValue", "meter", "acidity", "acidity", "polishingRatio", "polishing", "reason", "reason");
    private static final Set<String> PILOT = Set.of("JP04", "JP05", "KR03", "WEST02");

    @DynamicPropertySource static void isolatedDb(DynamicPropertyRegistry properties) {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        if (!"jdbc:mysql://127.0.0.1:3308/sakezuki_auth_it?serverTimezone=UTC&characterEncoding=UTF-8".equals(url)
                || !"auth_it".equals(System.getenv("AUTH_TEST_DB_USER"))
                || !System.getenv().getOrDefault("QUALITY_DB_MARKER", "").matches("[0-9a-f]{48}"))
            throw new IllegalStateException("Disposable MOCK database required");
        // Flyway나 fixture가 쓰기 전에 같은 컨테이너의 일회용 표식을 확인한다.
        try (var connection = java.sql.DriverManager.getConnection(url, "auth_it", System.getenv("AUTH_TEST_DB_PASSWORD"));
             var statement = connection.createStatement();
             var marker = statement.executeQuery("SELECT nonce FROM sakezuki_quality_marker.run_marker")) {
            if (!marker.next() || !System.getenv("QUALITY_DB_MARKER").equals(marker.getString(1)) || marker.next())
                throw new IllegalStateException("Wrong MOCK database");
        } catch (java.sql.SQLException invalid) {
            throw new IllegalStateException("Unable to verify disposable MOCK database");
        }
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> "auth_it");
        properties.add("spring.datasource.password", () -> System.getenv("AUTH_TEST_DB_PASSWORD"));
    }

    @TestConfiguration
    static class Isolation {
        @Bean @Primary SwitchableProvider mockGemini() { return new SwitchableProvider(); }
        @Bean StageTimers stageTimers() { return new StageTimers(); }
        @Bean SqlTimings sqlTimings(StageTimers timers) { return new SqlTimings(timers); }
    }

    static class SwitchableProvider implements GeminiRecommendService {
        volatile GeminiRecommendService delegate;
        public SakeRecommendCondition analyzeFood(String food) { return delegate.analyzeFood(food); }
        public List<SakeRerankItem> rerankSake(String food, SakeRecommendCondition condition, List<SakeRecommendCandidate> candidates) {
            return delegate.rerankSake(food, condition, candidates);
        }
        public List<CandidateAssessment> assessCandidates(PairingFood food, List<CandidateFacts> candidates) {
            return delegate.assessCandidates(food, candidates);
        }
        public List<RecommendedFoodResponse> recommendFood(com.sakezuki.backend.sake.dto.SakeDetailResponse sake) {
            throw new IllegalStateException("Only food-to-sake is allowed");
        }
    }

    record Food(String id, String name) {}
    record User(long id, String bearer) {}
    record Sample(UUID id, String foodId, String arm, String phase, int status, long httpNanos,
                  Map<String, Long> stageNanos, int attempts) {}

    @MockitoBean ChatClient.Builder unusedBuilder;
    @MockitoSpyBean CandidateRecommendationPolicy policy;
    @Autowired RecommendMapper mapper;
    @MockitoSpyBean RecommendServiceImpl engine;
    @MockitoSpyBean CandidateEvaluationCache candidateCache;
    @MockitoSpyBean CreditTransactions credits;
    @Autowired CreditMapper creditMapper;
    @Autowired SwitchableProvider mockGemini;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired JwtTokenProvider tokens;
    @Autowired RefreshTokenService refresh;
    @LocalServerPort int port;

    @Autowired StageTimers timers;
    private final List<Sample> samples = new ArrayList<>();
    private final Map<UUID, JsonNode> blind = new HashMap<>();

    @Test void pilotAndTimeoutUseRealHttpCreditAndCandidateCache() throws Exception {
        UUID runId = UUID.fromString(System.getenv("QUALITY_RUN_ID"));
        var directory = EvaluationTransport.claimRun(Path.of(System.getenv("QUALITY_RUN_ROOT")), runId);
        var manifest = json.readValue(System.getenv("QUALITY_MANIFEST"), tools.jackson.databind.node.ObjectNode.class);
        assertEquals("MOCK", manifest.path("approvedMode").asString());
        manifest.put("namespace", policy.namespace());
        assertEquals(PairingFood.VERSION, manifest.path("foodParserVersion").asString());
        var foods = foods("QUALITY_FOODS", manifest.path("foodInputSha256").asString(), 16);
        var rejected = foods("QUALITY_REJECTIONS", manifest.path("rejectionInputSha256").asString(), 5);
        assertEquals(manifest.path("inputUnsupported").valueStream().map(JsonNode::asString).toList(),
                rejected.stream().map(Food::id).toList());
        boolean seed = System.getenv("QUALITY_CATALOG") != null;
        var ids = catalog(manifest, seed);
        write(directory, "manifest.json", manifest);
        installTimers();
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(CandidateRecommendationService.class);
        var previousLevel = logger.getLevel();
        var rankTiming = new ch.qos.logback.core.AppenderBase<ch.qos.logback.classic.spi.ILoggingEvent>() {
            @Override protected void append(ch.qos.logback.classic.spi.ILoggingEvent event) {
                if (event.getMessage().equals("공용 후보 추천 hit={} 후보={} rankNanos={} totalNanos={}"))
                    timers.record("rank", ((Number) event.getArgumentArray()[2]).longValue());
            }
        };
        rankTiming.start();
        logger.addAppender(rankTiming);
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);

        try (var provider = new EvaluationProvider(); var http = HttpClient.newBuilder()
                .proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).build()) {
            provider.candidates(ids);
            if (seed) provider.useOfferedIds();
            var gate = seed ? EvaluationTransport.seedMock(provider.port()) : new EvaluationTransport(provider.port(), 16, BUDGET);
            try (var sdk = gate.sdk(Duration.ofSeconds(20))) {
                mockGemini.delegate = gate.service(sdk);
                pilot(http, foods, rejected, ids, gate, seed);
                assertEquals(16, provider.requests());
                assertEquals(16, gate.totals().attempts());
                assertEquals(16, gate.totals().logicalCalls());
                write(directory, "provider-mock.json", Map.of("totals", gate.totals(),
                        "latency", gate.totals().events().stream().collect(Collectors.groupingBy(
                                event -> event.stage() + "/" + event.state(),
                                Collectors.collectingAndThen(Collectors.toList(), events ->
                                        percentiles(events.stream().map(EvaluationTransport.Event::nanos).toList()))))));
            }
            timeoutAndRecovery(directory, http, provider, runId);
        } finally {
            mockGemini.delegate = null;
            logger.detachAppender(rankTiming);
            logger.setLevel(previousLevel);
            rankTiming.stop();
        }

        var shuffled = new ArrayList<>(blind.values());
        Collections.shuffle(shuffled);
        write(directory, "blind.json", Map.of("synthetic", true, "rows", shuffled,
                "scoringFields", List.of("적합성", "사실 오류", "자연스러움", "반복 횟수", "다양성", "취향 반영")));
        write(directory, "private-mapping.json", samples.stream().map(row -> Map.of("id", row.id(),
                "foodId", row.foodId(), "arm", row.arm(), "phase", row.phase())).toList());
        write(directory, "metrics.json", Map.of("samples", samples, "percentiles", summarize(samples)));
    }

    private void pilot(HttpClient http, List<Food> foods, List<Food> rejected, List<Long> ids, EvaluationTransport gate, boolean seed) throws Exception {
        var baseline = member("NONE");
        var sweet = member("SWEET");
        var dry = member("DRY");
        var warm = member("NONE");
        for (var food : foods) {
            if (!PILOT.contains(food.id())) continue;
            doReturn(false).when(policy).enabled();
            evaluate(http, food, baseline, "LEGACY", "MISS", 200, gate, 2, true);
            doReturn(true).when(policy).enabled();
            var defaultRows = evaluate(http, food, baseline, "OFF", "MISS", 200, gate, 2, true);
            if (!seed) assertEquals(ids.subList(0, 3), recommendationIds(defaultRows));
            doReturn(1).when(policy).rise();
            var sweetOne = evaluate(http, food, sweet, "SWEET_1", "HIT", 200, gate, 0, true);
            var dryOne = evaluate(http, food, dry, "DRY_1", "HIT", 200, gate, 0, true);
            doReturn(2).when(policy).rise();
            var sweetTwo = evaluate(http, food, sweet, "SWEET_2", "HIT", 200, gate, 0, true);
            var dryTwo = evaluate(http, food, dry, "DRY_2", "HIT", 200, gate, 0, true);
            if (!seed) {
                assertNotEquals(recommendationIds(defaultRows), recommendationIds(sweetOne));
                assertNotEquals(recommendationIds(sweetOne), recommendationIds(sweetTwo));
                assertNotEquals(recommendationIds(defaultRows), recommendationIds(dryOne));
                assertNotEquals(recommendationIds(dryOne), recommendationIds(dryTwo));
            }
            assertEquals(recommendationIds(defaultRows),
                    recommendationIds(evaluate(http, food, warm, "WARM", "HIT", 200, gate, 0, true)));
        }
        for (var food : foods) assertNotNull(PairingFood.parse(food.name()));
        for (var food : rejected) {
            assertThrows(ResponseStatusException.class, () -> PairingFood.parse(food.name()));
            evaluate(http, food, baseline, "OFF", "INPUT_UNSUPPORTED", 400, gate, 0, false);
        }
        assertEquals(4, db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_CANDIDATE_EVALUATION WHERE payload IS NOT NULL", Integer.class));
        if (seed) return;
        // 근거가 없는 6번은 카탈로그와 캐시를 수정하지 않고 동일 평가의 순위에서 보호되는지 확인한다.
        var facts = mapper.getCandidateFacts(ids).stream().collect(Collectors.toMap(CandidateFacts::sakeNo, value -> value));
        var rated = CandidateRanker.validate(List.of(assessment(ids.get(0), 1), assessment(ids.get(5), 2),
                assessment(ids.get(2), 3), assessment(ids.get(3), 4)), facts);
        var order = CandidateRanker.rank(rated, facts, com.sakezuki.backend.onboarding.OnboardingService.Taste.SWEET, 2);
        assertEquals(ids.get(5), order.top().get(1).assessment().sakeNo());
        assertFalse(facts.get(ids.get(5)).has(CandidateFacts.Evidence.METER));
    }

    private void timeoutAndRecovery(Path directory, HttpClient http, EvaluationProvider provider, UUID pilotId)
            throws Exception {
        var diagnosticId = UUID.randomUUID();
        var diagnosticDir = EvaluationTransport.claimRun(directory.getParent(), diagnosticId);
        provider.scenario(EvaluationProvider.Scenario.TIMEOUT);
        var gate = new EvaluationTransport(provider.port(), 1, BUDGET);
        var user = member("NONE");
        var food = new Food("JP01", "사시미");
        var key = UUID.randomUUID();
        try (var sdk = gate.sdk(Duration.ofMillis(900))) {
            mockGemini.delegate = gate.service(sdk);
            var started = System.nanoTime();
            assertEquals(500, request(http, user, food, key).statusCode());
            assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofSeconds(4)) < 0);
            assertEquals("TIMEOUT", gate.totals().events().getFirst().state());
            assertTrue(gate.totals().stopped());
            assertEquals(EvaluationTransport.RESERVATION, gate.totals().committedNanoUsd());
            assertEquals(10L, creditMapper.balance(user.id()));
            var failed = creditMapper.byKey(user.id(), key.toString());
            assertNotEquals("COMPLETED", failed.status());
            assertNull(failed.resultSnapshot());
            assertTrue(provider.delayedResponseAttempted());
            assertNull(creditMapper.byKey(user.id(), key.toString()).resultSnapshot());
            assertEquals(409, request(http, user, food, key).statusCode());
            assertEquals(1, gate.totals().attempts());
        }
        // 다른 음식의 생성이 전송 경계에 도달하면 이전 생성 잠금이 해제된 것이다.
        var recoveredId = UUID.randomUUID();
        try (var sdk = gate.sdk(Duration.ofSeconds(5))) {
            // 신규 생성 진입은 허용하되 중단된 실행의 외부 요청은 차단한다.
            mockGemini.delegate = gate.service(sdk);
            assertEquals(500, request(http, user, new Food("JP02", "초밥"), recoveredId).statusCode());
            assertTrue(gate.totals().blocked() > 0);
            assertEquals(10L, creditMapper.balance(user.id()));
        }
        assertEquals(17, provider.requests());
        write(diagnosticDir, "diagnostic.json", Map.of("runId", diagnosticId, "pilot", pilotId, "timeoutMs", 900,
                "upstream", gate.totals(), "httpFailure", 500, "replayStatus", 409, "restoredBalance", 10,
                "lateSnapshot", false));
        write(directory, "diagnostic-reference.json", Map.of("runId", diagnosticId, "attempts", 1));
    }

    private JsonNode evaluate(HttpClient http, Food food, User user, String arm, String phase, int expectedStatus,
                              EvaluationTransport gate, int expectedAttempts, boolean score) throws Exception {
        UUID requestKey = UUID.randomUUID();
        int before = gate.totals().attempts();
        long balance = creditMapper.balance(user.id());
        timers.reset();
        long started = System.nanoTime();
        var response = request(http, user, food, requestKey);
        long elapsed = System.nanoTime() - started;
        var stageNanos = timers.snapshot();
        UUID id = UUID.randomUUID();
        assertEquals(expectedStatus, response.statusCode());
        int attempts = gate.totals().attempts() - before;
        assertEquals(expectedAttempts, attempts);
        samples.add(new Sample(id, food.id(), arm, phase, response.statusCode(), elapsed, stageNanos, attempts));
        if (!score) {
            assertEquals(balance, creditMapper.balance(user.id()));
            assertNull(creditMapper.byKey(user.id(), requestKey.toString()));
            return null;
        }
        assertEquals(balance - 1, creditMapper.balance(user.id()));
        var stored = creditMapper.byKey(user.id(), requestKey.toString());
        assertEquals("COMPLETED", stored.status());
        assertNotNull(stored.resultSnapshot());
        if (phase.equals("MISS")) {
            assertEquals(response.body(), request(http, user, food, requestKey).body());
            assertEquals(balance - 1, creditMapper.balance(user.id()));
            assertEquals(before + attempts, gate.totals().attempts());
        }
        var output = json.readTree(response.body());
        assertEquals(3, output.path("recommendations").size());
        var row = json.createObjectNode().put("id", id.toString()).put("food", food.name());
        var arr = row.putArray("top");
        output.path("recommendations").forEach(item -> {
            var sake = arr.addObject();
            CATALOG_FIELDS.forEach((source, target) -> {
                if (item.has(source)) sake.set(target, item.get(source));
            });
        });
        blind.put(id, row);
        return output;
    }

    private HttpResponse<String> request(HttpClient client, User user, Food food, UUID key) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/recommend/sake"))
                .timeout(Duration.ofSeconds(50)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + user.bearer()).header("Idempotency-Key", key.toString())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("food", food.name()))))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private User member(String taste) {
        var email = UUID.randomUUID() + "@example.invalid";
        db.update("INSERT INTO MEMBER(email,name,address1,phone) VALUES(?,'합성 회원','합성 주소',?)",
                email, UUID.randomUUID().toString().substring(0, 15));
        long member = db.queryForObject("SELECT no FROM MEMBER WHERE email=?", Long.class, email);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_USER')", member);
        long now = Instant.now().getEpochSecond();
        db.update("INSERT INTO MEMBER_VERIFICATION VALUES(?,'mock','mock',?,?,TRUE)", member, now, now);
        db.update("INSERT INTO MEMBER_ONBOARDING(member_no,taste,personalization,stage) VALUES(?,?,?,'OPTIONAL')",
                member, taste, !taste.equals("NONE"));
        credits.grantInitial(member);
        String bearer = tokens.createAccessToken(new CustomUserDetails(member, email, null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))), refresh.issue(member).familyId());
        return new User(member, bearer);
    }

    private List<Food> foods(String variable, String digest, int expected) {
        String input = new String(Base64.getDecoder().decode(System.getenv(variable)), StandardCharsets.UTF_8);
        assertEquals(digest, CandidateRecommendationPolicy.digest(input));
        var foods = input.lines().map(line -> line.split("\t", 2)).map(row -> new Food(row[0], row[1])).toList();
        assertEquals(expected, foods.size());
        assertEquals(expected, foods.stream().map(Food::id).distinct().count());
        return foods;
    }

    private List<Long> catalog(JsonNode manifest, boolean seed) throws IOException {
        assertEquals("31", db.queryForObject("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1", String.class));
        db.update("DELETE FROM SAKE_RECOMMEND_PROFILE");
        db.update("DELETE FROM RECOMMEND_SAKE");
        if (seed) return seedCatalog(manifest);
        String fixture;
        try (var resource = getClass().getResourceAsStream("/recommend-quality/catalog.csv")) {
            fixture = new String(Objects.requireNonNull(resource).readAllBytes(), StandardCharsets.UTF_8);
        }
        assertEquals(manifest.path("fixtureSha256").asString(), CandidateRecommendationPolicy.digest(fixture));
        db.update("INSERT INTO BREWERY(source_id,name_ja,name_ko) VALUES('mock-pairings','評価用','합성 양조장')");
        long brewery = db.queryForObject("SELECT no FROM BREWERY WHERE source_id='mock-pairings'", Long.class);
        var ids = new ArrayList<Long>();
        int index = 0;
        for (String line : fixture.lines().skip(1).toList()) {
            String[] row = line.split(",", -1);
            long source = 900_000_000L + ++index;
            db.update("""
                    INSERT INTO SAKE(source_id,brewery_no,name_ja,name_ko,sake_type,sake_meter_value,acidity,polishing_ratio)
                    VALUES(?,?,?,?,?,?,?,?)
                    """, source, brewery, row[0], row[0], row[1], optional(row[2]), optional(row[3]), row[4]);
            long id = db.queryForObject("SELECT no FROM SAKE WHERE source_id=?", Long.class, source);
            db.update("""
                    INSERT INTO SAKE_RECOMMEND_PROFILE(sake_no,sake_meter_min,sake_meter_max,acidity_min,
                        acidity_max,polishing_ratio_min,polishing_ratio_max) VALUES(?,?,?,?,?,?,?)
                    """, id, number(row[2]), number(row[2]), number(row[3]), number(row[3]), number(row[4]), number(row[4]));
            ids.add(id);
        }
        assertEquals(7, ids.size());
        return ids;
    }

    private List<Long> seedCatalog(JsonNode manifest) {
        String fixture = new String(Base64.getDecoder().decode(System.getenv("QUALITY_CATALOG")), StandardCharsets.UTF_8);
        assertEquals(manifest.path("fixtureSha256").asString(), CandidateRecommendationPolicy.digest(fixture));
        var ids = new ArrayList<Long>();
        for (JsonNode row : json.readTree(fixture).path("products")) {
            long no = row.path("no").asLong();
            assertEquals(1, db.update("""
                    UPDATE SAKE SET name_ja=?, name_ko=?, sake_type=?, rice=?, rice_ko=?, sake_meter_value=?,
                       acidity=?, polishing_ratio=?, alcohol_percentage=?, image_url=NULL
                    WHERE no=? AND brewery_no=?
                    """, field(row, "name_ja"), field(row, "name_ko"), field(row, "sake_type"), field(row, "rice"),
                    field(row, "rice_ko"), field(row, "sake_meter_value"), field(row, "acidity"),
                    field(row, "polishing_ratio"), field(row, "alcohol_percentage"), no, row.path("brewery_no").asLong()));
            assertEquals(field(row, "prefecture"), db.queryForObject(
                    "SELECT prefecture FROM BREWERY WHERE no=?", String.class, row.path("brewery_no").asLong()));
            JsonNode profile = row.path("profile");
            db.update("""
                    INSERT INTO SAKE_RECOMMEND_PROFILE(sake_no,sake_meter_min,sake_meter_max,acidity_min,
                        acidity_max,polishing_ratio_min,polishing_ratio_max) VALUES(?,?,?,?,?,?,?)
                    """, no, field(profile, "sake_meter_min"), field(profile, "sake_meter_max"), field(profile, "acidity_min"),
                    field(profile, "acidity_max"), field(profile, "polishing_ratio_min"), field(profile, "polishing_ratio_max"));
            ids.add(no);
        }
        assertEquals(72, ids.size());
        assertEquals(72, ids.stream().distinct().count());
        return ids;
    }

    private static String field(JsonNode row, String field) { return row.path(field).asString(null); }

    private void installTimers() {
        doAnswer(call -> timers.time("evaluationCache", call)).when(candidateCache).read(anyString());
        doAnswer(call -> timers.time("engine", call)).when(engine).sakeRecommendList(anyString(), nullable(com.sakezuki.backend.onboarding.OnboardingService.Taste.class));
        doAnswer(call -> timers.time("creditReserve", call)).when(credits).reserve(anyLong(), anyString(), anyString(), anyString(), anyString(), nullable(CreditTransactions.Approval.class), nullable(String.class));
        doAnswer(call -> timers.time("creditComplete", call)).when(credits).complete(anyLong(), anyString(), anyString());
        doAnswer(call -> timers.time("creditRefund", call)).when(credits).refund(anyLong(), anyString(), anyBoolean());
    }

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    record SqlTimings(StageTimers timers) implements Interceptor {
        @Override public Object intercept(Invocation invocation) throws Throwable {
            String id = ((MappedStatement) invocation.getArgs()[0]).getId();
            String stage = switch (id.substring(id.lastIndexOf('.') + 1)) {
                case "getSakeRecommendCandidates" -> "dbCandidates";
                case "getCandidateFacts" -> "dbFacts";
                case "getCandidateSnapshots" -> "dbCandidateSnapshot";
                case "getSakeRecommendList" -> "legacyCache";
                default -> null;
            };
            if (stage == null) return invocation.proceed();
            long started = System.nanoTime();
            try { return invocation.proceed(); }
            finally { timers.record(stage, System.nanoTime() - started); }
        }
    }

    static class StageTimers {
        private final Map<String, LongAdder> times = new ConcurrentHashMap<>();
        void reset() { times.clear(); }
        Map<String, Long> snapshot() {
            return times.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, value -> value.getValue().sum()));
        }
        void record(String stage, long nanos) {
            times.computeIfAbsent(stage, key -> new LongAdder()).add(nanos);
        }
        Object time(String stage, InvocationOnMock invocation) throws Throwable {
            long started = System.nanoTime();
            try { return invocation.callRealMethod(); }
            catch (org.mockito.exceptions.base.MockitoException error) {
                throw new IllegalStateException("MOCK stage interception failed at " + stage);
            } finally { record(stage, System.nanoTime() - started); }
        }
    }

    private static List<Long> recommendationIds(JsonNode output) {
        return output.path("recommendations").valueStream().map(row -> row.path("no").asLong()).toList();
    }

    private static CandidateAssessment assessment(long id, int rank) {
        return new CandidateAssessment(id, CandidateAssessment.Grade.STRONG, rank, CandidateAssessment.Reason.SALT,
                List.of(CandidateFacts.Evidence.STYLE));
    }

    private static Map<String, Map<String, Object>> summarize(List<Sample> rows) {
        return rows.stream().collect(Collectors.groupingBy(row -> row.arm() + "/" + row.phase())).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, group -> {
                    var sorted = group.getValue().stream().map(Sample::httpNanos).sorted().toList();
                    int n = sorted.size();
                    long successes = group.getValue().stream().filter(row -> row.status() == 200).count();
                    boolean rejected = group.getKey().endsWith("INPUT_UNSUPPORTED");
                    return Map.of("n", n, "success", successes, "failures", rejected ? 0 : n - successes,
                            "unsupported", rejected ? n : 0, "errorRate", rejected ? 0 : (n - successes) / (double) n,
                            "p50Nanos", sorted.get((n - 1) / 2), "p95Nanos", sorted.get((int) Math.ceil(n * .95) - 1),
                            "stages", group.getValue().stream().flatMap(row -> row.stageNanos().entrySet().stream())
                                    .collect(Collectors.groupingBy(Map.Entry::getKey,
                                            Collectors.mapping(Map.Entry::getValue, Collectors.collectingAndThen(
                                                    Collectors.toList(), QualityEvaluationMySqlTests::percentiles)))));
                }));
    }

    private static Map<String, Number> percentiles(List<Long> values) {
        var sorted = values.stream().sorted().toList();
        return Map.of("n", sorted.size(), "p50Nanos", sorted.get((sorted.size() - 1) / 2),
                "p95Nanos", sorted.get((int) Math.ceil(sorted.size() * .95) - 1));
    }

    private void write(Path directory, String name, Object content) throws IOException {
        Files.writeString(directory.resolve(name), json.writerWithDefaultPrettyPrinter().writeValueAsString(content));
    }
    private static String optional(String value) { return value.isEmpty() ? null : value; }
    private static BigDecimal number(String value) { return value.isEmpty() ? null : new BigDecimal(value); }
}
