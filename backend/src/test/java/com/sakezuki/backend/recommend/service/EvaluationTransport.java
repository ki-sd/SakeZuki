package com.sakezuki.backend.recommend.service;

import com.google.genai.Client;
import com.google.genai.types.ClientOptions;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.*;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.Buffer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

final class EvaluationTransport implements Interceptor {
    static final String MODEL = "gemini-3.5-flash-lite";
    static final String ENDPOINT = "/v1beta/models/" + MODEL + ":generateContent";
    static final int INPUT = 12_000;
    static final int OUTPUT = 2_048;
    static final long RESERVATION = INPUT * 300L + OUTPUT * 2500L;
    static final long BUDGET = 150_000_000L; // USD의 10억분의 1 단위
    private static final JsonMapper JSON = new JsonMapper();
    private static final long MAX_RESPONSE_BYTES = 64 * 1024;
    private final int port;
    private final int bodyLimit;
    private final LiveEvaluationPolicy live;
    private final int maxAttempts;
    private final long budget;
    private final ThreadLocal<Attempt> active = new ThreadLocal<>();
    private final List<Event> events = new ArrayList<>();
    private int logicalCalls;
    private int attempts;
    private int blocked;
    private long committed;
    private boolean stopped;
    private boolean quotaClosed;

    enum Stage { ANALYSIS, LEGACY_RANK, CANDIDATES }
    record Usage(long prompt, long output, long thoughts, long cached, Long total) {
        long cost() { return (prompt - cached) * 300 + cached * 30 + (output + thoughts) * 2500; }
    }
    record Event(int attempt, Stage stage, String state, Integer httpStatus, long nanos,
                 Usage usage, String modelVersion, String serviceTier, long reservedNanoUsd, Long estimatedNanoUsd) {}
    record Totals(int logicalCalls, int attempts, int blocked, long committedNanoUsd, boolean stopped, List<Event> events) {}
    private static final class Attempt {
        private final Stage stage;
        private int number;
        private boolean exchangeStarted;
        private Integer wireStatus;
        Attempt(Stage stage) { this.stage = stage; }
    }

    EvaluationTransport(int port, int maxAttempts, long budget) {
        this(port, maxAttempts, budget, INPUT, null);
    }

    static EvaluationTransport seedMock(int port) {
        return new EvaluationTransport(port, 16, BUDGET, LiveEvaluationPolicy.BODY_LIMIT, null);
    }

    static EvaluationTransport live(LiveEvaluationPolicy policy, int maxAttempts, long budget) {
        return new EvaluationTransport(443, maxAttempts, budget, LiveEvaluationPolicy.BODY_LIMIT,
                java.util.Objects.requireNonNull(policy));
    }

    private EvaluationTransport(int port, int maxAttempts, long budget, int bodyLimit, LiveEvaluationPolicy live) {
        if (port < 1 || maxAttempts < 1 || maxAttempts > 16 || budget < 1 || budget > BUDGET)
            throw new IllegalArgumentException("Invalid evaluation limits");
        this.port = port;
        this.maxAttempts = maxAttempts;
        this.budget = budget;
        this.bodyLimit = bodyLimit;
        this.live = live;
    }

    static Path claimRun(Path root, UUID run) throws IOException {
        Files.createDirectories(root);
        // 종료 후에도 실행 ID를 남겨 재시작이 기존 한도를 초기화하지 못하게 한다.
        return Files.createDirectory(root.resolve(run.toString()), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));
    }

    synchronized Totals totals() {
        return new Totals(logicalCalls, attempts, blocked, committed, stopped || quotaClosed, List.copyOf(events));
    }

    OkHttpClient client(Duration timeout) {
        return new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).connectTimeout(timeout).readTimeout(timeout).writeTimeout(timeout)
                .callTimeout(timeout).addInterceptor(this).addNetworkInterceptor(chain -> {
                    var operation = active.get();
                    if (!acceptsEndpoint(chain.request())) reject();
                    // OkHttp의 내부 follow-up도 연결마다 이 경계를 다시 통과한다.
                    startExchange(operation);
                    var response = chain.proceed(chain.request());
                    operation.wireStatus = response.code();
                    return response;
                }).build();
    }

    Client sdk(Duration timeout) {
        if (live != null) throw new IllegalStateException("LIVE requires the isolated SDK configuration");
        return sdk(timeout, "http://127.0.0.1:" + port, "mock-fixture");
    }

    Client liveSdk(String evaluationKey) {
        if (live == null || evaluationKey == null || evaluationKey.isBlank())
            throw new IllegalStateException("Approved evaluation client required");
        return sdk(Duration.ofSeconds(20), LiveEvaluationPolicy.ORIGIN, evaluationKey);
    }

    private Client sdk(Duration timeout, String origin, String key) {
        return Client.builder().vertexAI(false).apiKey(key).httpOptions(HttpOptions.builder()
                        .baseUrl(origin).apiVersion("v1beta")
                        .timeout(Math.toIntExact(timeout.toMillis())).retryOptions(HttpRetryOptions.builder().attempts(1))
                        .build())
                .clientOptions(ClientOptions.builder().customHttpClient(client(timeout)).build()).build();
    }

    GeminiRecommendService service(Client sdk) {
        var options = GoogleGenAiChatOptions.builder().model(MODEL).temperature(0.4).maxOutputTokens(OUTPUT);
        if (live != null) options.candidateCount(1)
                .thinkingLevel(org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel.MINIMAL)
                .serviceTier(org.springframework.ai.google.genai.common.GoogleGenAiServiceTier.STANDARD);
        var model = GoogleGenAiChatModel.builder().genAiClient(sdk)
                .options(options.build())
                .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0))).build();
        var delegate = new GeminiRecommendServiceImpl(ChatClient.builder(model));
        return new GeminiRecommendService() {
            public SakeRecommendCondition analyzeFood(String food) {
                return one(Stage.ANALYSIS, () -> delegate.analyzeFood(food));
            }
            public List<SakeRerankItem> rerankSake(String food, SakeRecommendCondition condition, List<SakeRecommendCandidate> candidates) {
                return one(Stage.LEGACY_RANK, () -> delegate.rerankSake(food, condition, candidates));
            }
            public List<CandidateAssessment> assessCandidates(PairingFood food, List<CandidateFacts> candidates) {
                return one(Stage.CANDIDATES, () -> delegate.assessCandidates(food, candidates));
            }
            public List<RecommendedFoodResponse> recommendFood(com.sakezuki.backend.sake.dto.SakeDetailResponse sake) {
                throw new IllegalStateException("Only food-to-sake is allowed");
            }
        };
    }

    <T> T one(Stage stage, Supplier<T> work) {
        if (active.get() != null) throw new IllegalStateException("Nested provider operation");
        synchronized (this) { logicalCalls++; }
        active.set(new Attempt(stage));
        try {
            return work.get();
        } catch (RuntimeException failure) {
            // 공급자/SDK 예외에 요청 또는 응답 본문이 포함될 수 있어 앱 쪽에는 고정 메시지만 전달한다.
            throw new IllegalStateException("Evaluation provider operation failed");
        } finally {
            active.remove();
        }
    }

    @Override public Response intercept(Chain chain) throws IOException {
        Request request = verifyRequest(chain.request());
        Attempt operation = active.get();
        reserve(operation);
        long start = System.nanoTime();
        Usage usage = null;
        String model = null;
        String tier = null;
        Integer status = null;
        String state = "RESPONSE_LOST";
        boolean violation = false;
        try {
            Response response = chain.proceed(request);
            status = response.code();
            if (!response.isSuccessful()) {
                state = status >= 300 && status < 400 ? "REDIRECT" : "HTTP_ERROR";
                return response;
            }
            try {
                var payload = response.peekBody(MAX_RESPONSE_BYTES + 1);
                if (payload.contentLength() > MAX_RESPONSE_BYTES) {
                    response.close();
                    state = "RESPONSE_LIMIT";
                    violation = true;
                    throw new IOException("MOCK response limit");
                }
                JsonNode data = JSON.readTree(payload.bytes());
                var receivedModel = data.path("modelVersion").asString("");
                String receivedTier = data.path("serviceTier").asString("");
                boolean allowedModel = live == null ? receivedModel.equals(MODEL) || receivedModel.equals(MODEL + "-fixture")
                        : LiveEvaluationPolicy.acceptsResponse(receivedModel, receivedTier);
                if (!allowedModel) {
                    response.close();
                    state = live == null ? "MODEL_MISMATCH" : "MODEL_OR_TIER_MISMATCH";
                    violation = true;
                    throw new IOException("Unexpected MOCK model version");
                }
                model = receivedModel;
                if (live != null) receivedTier = receivedTier.toLowerCase(java.util.Locale.ROOT);
                if (List.of("standard", "priority", "flex").contains(receivedTier)) tier = receivedTier;
                var metadata = data.path("usageMetadata");
                usage = usage(metadata);
                if (usage == null && outsideLimits(metadata)) {
                    response.close();
                    state = "USAGE_LIMIT";
                    violation = true;
                    throw new IOException("MOCK usage exceeded limits");
                }
                state = usage == null ? "USAGE_UNKNOWN" : "OK";
                return response;
            } catch (RuntimeException invalidJson) {
                response.close();
                state = "INVALID_JSON";
                throw new IOException("Invalid MOCK response");
            } catch (IOException readFailure) {
                response.close();
                throw readFailure;
            }
        } catch (SocketTimeoutException timeout) {
            state = "TIMEOUT";
            throw timeout;
        } catch (ConnectException refused) {
            state = "CONNECTION_FAILED";
            throw refused;
        } catch (java.io.InterruptedIOException cancelled) {
            state = "TIMEOUT";
            throw cancelled;
        } catch (IOException failure) {
            if (status == null && operation.wireStatus != null && operation.wireStatus >= 400) {
                state = "HTTP_ERROR";
                status = operation.wireStatus;
            } else if (state.equals("RESPONSE_LOST") && chain.call().isCanceled()) {
                state = "TIMEOUT";
            }
            throw failure;
        } finally {
            settle(operation, start, usage, model, tier, status, state, violation);
        }
    }

    private boolean acceptsEndpoint(Request request) {
        if (live != null) return LiveEvaluationPolicy.acceptsEndpoint(request);
        var url = request.url();
        return url.scheme().equals("http") && url.host().equals("127.0.0.1") && url.port() == port
                && url.query() == null && url.fragment() == null && url.username().isEmpty() && url.password().isEmpty()
                && request.method().equals("POST") && url.encodedPath().equals(ENDPOINT);
    }

    private Request verifyRequest(Request request) throws IOException {
        if (!acceptsEndpoint(request) || request.body() == null || request.body().contentLength() < 0
                || request.body().contentLength() > bodyLimit) reject();
        var serialized = new Buffer();
        request.body().writeTo(serialized);
        if (serialized.size() > bodyLimit) reject();
        byte[] body = serialized.readByteArray();
        try {
            var data = JSON.readTree(body);
            var config = data.path("generationConfig");
            // LIVE은 정확한 직렬화 바이트의 토큰 증거가 필요하다. MOCK은 페이로드 크기만 검사한다.
            if (!config.path("maxOutputTokens").isIntegralNumber()
                    || config.path("maxOutputTokens").asLong() < 1 || config.path("maxOutputTokens").asLong() > OUTPUT
                    || data.has("tools") || data.has("cachedContent") || live != null && !live.acceptsPayload(body, data)) reject();
        } catch (RuntimeException invalid) {
            reject();
        }
        // 토큰 증거를 확인한 바이트를 그대로 보내고 SDK 본문을 다시 직렬화하지 않는다.
        return live == null ? request : request.newBuilder()
                .method(request.method(), okhttp3.RequestBody.create(body, request.body().contentType())).build();
    }

    private synchronized void reject() throws IOException {
        blocked++;
        throw new IOException("Evaluation transport blocked");
    }

    private synchronized void reserve(Attempt operation) throws IOException {
        if (stopped || quotaClosed || operation == null || operation.number != 0) reject();
        if (attempts >= maxAttempts || committed > budget - RESERVATION) {
            quotaClosed = true;
            reject();
        }
        committed += RESERVATION;
        operation.number = ++attempts;
    }

    private synchronized void startExchange(Attempt operation) throws IOException {
        if (stopped || operation == null || operation.number == 0 || operation.exchangeStarted) reject();
        operation.exchangeStarted = true;
    }

    private synchronized void settle(Attempt operation, long start, Usage usage, String model, String tier,
                                     Integer status, String state, boolean violation) {
        if (violation || state.equals("TIMEOUT") || state.equals("RESPONSE_LOST")) stopped = true;
        Long estimated = usage == null ? null : usage.cost();
        if (estimated != null) committed -= RESERVATION - estimated;
        events.add(new Event(operation.number, operation.stage, state, status, System.nanoTime() - start,
                usage, model, tier, RESERVATION, estimated));
    }

    private static Usage usage(JsonNode metadata) {
        Long prompt = token(metadata, "promptTokenCount");
        Long output = token(metadata, "candidatesTokenCount");
        Long thoughts = optionalToken(metadata, "thoughtsTokenCount");
        Long cached = optionalToken(metadata, "cachedContentTokenCount");
        if (prompt == null || output == null || thoughts == null || cached == null
                || cached > prompt || outsideLimits(metadata)) return null;
        return new Usage(prompt, output, thoughts, cached, token(metadata, "totalTokenCount"));
    }

    private static boolean outsideLimits(JsonNode metadata) {
        Long prompt = token(metadata, "promptTokenCount");
        Long output = token(metadata, "candidatesTokenCount");
        Long thoughts = token(metadata, "thoughtsTokenCount");
        return prompt != null && prompt > INPUT || output != null && output > OUTPUT
                || thoughts != null && thoughts > OUTPUT
                || output != null && thoughts != null && output <= OUTPUT && thoughts <= OUTPUT && output + thoughts > OUTPUT;
    }

    private static Long optionalToken(JsonNode node, String name) {
        return node.has(name) ? token(node, name) : Long.valueOf(0);
    }

    private static Long token(JsonNode node, String name) {
        var count = node.path(name);
        return count.isIntegralNumber() && count.canConvertToLong() && count.asLong() >= 0 ? count.asLong() : null;
    }
}
