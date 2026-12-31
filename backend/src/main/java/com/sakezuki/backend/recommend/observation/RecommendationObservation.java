package com.sakezuki.backend.recommend.observation;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public final class RecommendationObservation implements AutoCloseable {
    public enum Cache { UNOBSERVED, NOT_APPLICABLE, HIT, MISS, RECHECK_HIT, ERROR }
    public enum Stage { CANDIDATES, CACHE, MODEL, VALIDATION_RANK }
    public enum Failure { NO_CANDIDATES, INPUT, PROVIDER_TIMEOUT, PROVIDER_LIMIT, PROVIDER_ERROR,
        RESPONSE_FORMAT, CACHE_ERROR, GENERATION_BUSY, INTERNAL }

    public record Tokens(Integer input, Integer output, Integer total, Integer cached, Integer thoughts) {}
    public record Attempt(String model, Integer httpStatus, long millis, boolean retry, boolean timeout, Tokens tokens) {}
    public record Metrics(Cache cache, boolean legacyReuse, boolean transportComplete, long totalMillis,
                          Map<Stage, Long> stageMillis, Failure failure, List<Attempt> attempts) {}

    // 동기 추천 요청 스레드에서만 공유한다. 재열람·멱등 재사용은 스코프를 열지 않는다.
    private static final ThreadLocal<RecommendationObservation> ACTIVE = new ThreadLocal<>();
    private static final int MAX_ATTEMPTS = 64;
    private final RecommendationObservation previous;
    private final long started = System.nanoTime();
    private final Map<Stage, Long> nanos = new EnumMap<>(Stage.class);
    private final List<Attempt> attempts = new ArrayList<>();
    private Cache cache = Cache.UNOBSERVED;
    private Failure failure;
    private boolean legacyReuse;
    private boolean transportComplete = true;

    private RecommendationObservation() {
        previous = ACTIVE.get();
        ACTIVE.set(this);
    }

    public static RecommendationObservation open() { return new RecommendationObservation(); }
    public static RecommendationObservation current() { return ACTIVE.get(); }

    public static long elapsed(long started) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }

    public static <T> T timed(Stage stage, Supplier<T> operation) {
        var observation = current();
        if (observation == null) return operation.get();
        long start = System.nanoTime();
        try { return operation.get(); }
        finally { observation.nanos.merge(stage, System.nanoTime() - start, Long::sum); }
    }

    public static void cache(Cache result) {
        var observation = current();
        if (observation != null) observation.cache = result;
    }

    public static void reusedLegacy() {
        var observation = current();
        if (observation != null) observation.legacyReuse = true;
    }

    public static void failure(Failure category) {
        var observation = current();
        if (observation != null && observation.failure == null) observation.failure = category;
    }

    int attemptCount() { return attempts.size(); }

    void append(String model, Integer status, long millis, boolean retry, boolean timeout) {
        if (attempts.size() >= MAX_ATTEMPTS) {
            transportComplete = false;
            return;
        }
        attempts.add(new Attempt(model, status, millis, retry, timeout, null));
    }

    public void modelFinished(int firstAttempt, Tokens tokens, RuntimeException error) {
        if (attempts.size() == firstAttempt) transportComplete = false;
        if (error == null && attempts.size() > firstAttempt && transportComplete && tokens != null) {
            int index = attempts.size() - 1;
            Attempt last = attempts.get(index);
            if (last.httpStatus() != null && last.httpStatus() / 100 == 2)
                attempts.set(index, new Attempt(last.model(), last.httpStatus(), last.millis(), last.retry(), last.timeout(), tokens));
        }
        if (error == null) return;
        Attempt last = attempts.size() > firstAttempt ? attempts.getLast() : null;
        if (timeout(error) || last != null && last.timeout()) {
            if (last != null && !last.timeout())
                attempts.set(attempts.size() - 1, new Attempt(last.model(), last.httpStatus(), last.millis(), last.retry(), true, last.tokens()));
            failure(Failure.PROVIDER_TIMEOUT);
        }
        else if (last != null && Integer.valueOf(429).equals(last.httpStatus())) failure(Failure.PROVIDER_LIMIT);
        else if (last != null && (last.httpStatus() == null || last.httpStatus() / 100 != 2)) failure(Failure.PROVIDER_ERROR);
        else if (last != null) failure(Failure.RESPONSE_FORMAT);
    }

    static boolean timeout(Throwable error) {
        for (int depth = 0; error != null && depth < 16; depth++, error = error.getCause())
            if (error instanceof SocketTimeoutException || error instanceof java.net.http.HttpTimeoutException
                    || error instanceof java.util.concurrent.TimeoutException) return true;
        return false;
    }

    private int firstAttempt;

    public int beginModel() {
        firstAttempt = attempts.size();
        return firstAttempt;
    }

    boolean retry() { return attempts.size() > firstAttempt; }

    public Metrics snapshot() {
        var stages = new EnumMap<Stage, Long>(Stage.class);
        nanos.forEach((stage, time) -> stages.put(stage, TimeUnit.NANOSECONDS.toMillis(time)));
        return new Metrics(cache, legacyReuse, transportComplete, elapsed(started), Map.copyOf(stages), failure, List.copyOf(attempts));
    }

    @Override public void close() {
        if (previous == null) ACTIVE.remove();
        else ACTIVE.set(previous);
    }
}
