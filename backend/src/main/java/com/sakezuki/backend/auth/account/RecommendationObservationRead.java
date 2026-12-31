package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.recommend.observation.RecommendationObservation.Metrics;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
class RecommendationObservationRead {
    private static final String JOIN = """
            LEFT JOIN RECOMMEND_OBSERVATION o ON o.request_id=q.id AND o.expires_at_epoch>:now
            """;
    private static final String ATTEMPTS = """
            , attempts AS (
                SELECT s.dayNumber,j.*
                FROM scoped s JOIN JSON_TABLE(COALESCE(s.metrics,JSON_OBJECT()),'$.attempts[*]' COLUMNS (
                    model VARCHAR(128) PATH '$.model', status INT PATH '$.httpStatus',
                    millis BIGINT PATH '$.millis', retry BOOLEAN PATH '$.retry',
                    timeout BOOLEAN PATH '$.timeout', inputTokens INT PATH '$.tokens.input',
                    outputTokens INT PATH '$.tokens.output', totalTokens INT PATH '$.tokens.total',
                    cachedTokens INT PATH '$.tokens.cached', thoughtTokens INT PATH '$.tokens.thoughts'
                )) j
            )
            """;

    private static final String ATTEMPT_COUNTS = """
            COUNT(*) attempts,COUNT(IF(status BETWEEN 200 AND 299,1,NULL)) succeeded,
            COUNT(IF(status IS NULL OR status NOT BETWEEN 200 AND 299,1,NULL)) failed,
            COUNT(IF(retry,1,NULL)) retries,COUNT(IF(timeout,1,NULL)) timeouts,
            COUNT(IF(status=429,1,NULL)) limited,
            SUM(inputTokens) inputTokens,SUM(outputTokens) outputTokens,SUM(totalTokens) totalTokens,
            SUM(cachedTokens) cachedTokens,SUM(thoughtTokens) thoughtTokens,
            COUNT(IF(inputTokens IS NULL OR outputTokens IS NULL OR totalTokens IS NULL,1,NULL)) missingUsage
            """;

    record Coverage(long observed, long completeTransport, long completeAttempts, long cacheEligible, long hit, long miss,
                    long recheckHit, long cacheError, long notApplicable, long cacheUnobserved, long withoutCalls,
                    long reusedWithoutCalls, long legacyWithoutCalls, long timedOutRequests) {}
    record Usage(String model, long attempts, long succeeded, long failed, long retries, long timeouts, long limited,
                 Long inputTokens, Long outputTokens, Long totalTokens, Long cachedTokens,
                 Long thoughtTokens, long missingUsage) {}
    record UsageDay(LocalDate date, long observed, long attempts) {}
    record Latency(String metric, long samples, double averageMillis, long p50Millis, long p95Millis) {}
    record FailureCount(String type, long requests) {}
    record Analytics(Coverage coverage, Usage usage, List<Usage> models, List<UsageDay> days,
                     List<Latency> latency, List<FailureCount> failures) {}

    private final JdbcClient db;
    private final ObjectMapper json;

    Metrics detail(String id, long now) {
        return db.sql("""
                SELECT metrics FROM RECOMMEND_OBSERVATION WHERE request_id=:id AND expires_at_epoch>:now
                """).param("id", id).param("now", now).query(String.class).optional()
                .map(value -> json.readValue(value, Metrics.class)).orElse(null);
    }

    Analytics analytics(String from, String where, Map<String, Object> params) {
        // 기존 기간·회원 조건을 그대로 재사용하고 요청 UUID로 최대 한 행만 조인한다.
        String scoped = """
                WITH scoped AS (
                    SELECT q.status,o.metrics,
                        (q.created_at_epoch+32400) DIV 86400 dayNumber,
                        o.metrics->>'$.cache' cacheResult,
                        o.metrics->>'$.transportComplete'='true' complete,
                        o.metrics->>'$.legacyReuse'='true' legacyReuse,
                        o.metrics->>'$.failure' failure,
                        CAST(o.metrics->>'$.totalMillis' AS UNSIGNED) totalMillis,
                        JSON_LENGTH(o.metrics,'$.attempts') callCount
                """ + from + JOIN + where + "\n)\n";
        var coverage = db.sql(scoped + """
                SELECT COUNT(metrics) observed,COUNT(IF(complete,1,NULL)) completeTransport,
                       COALESCE(SUM(IF(complete,callCount,0)),0) completeAttempts,
                       COUNT(IF(cacheResult IN ('HIT','MISS','RECHECK_HIT','ERROR'),1,NULL)) cacheEligible,
                       COUNT(IF(cacheResult='HIT',1,NULL)) hit,COUNT(IF(cacheResult='MISS',1,NULL)) miss,
                       COUNT(IF(cacheResult='RECHECK_HIT',1,NULL)) recheckHit,
                       COUNT(IF(cacheResult='ERROR',1,NULL)) cacheError,
                       COUNT(IF(cacheResult='NOT_APPLICABLE',1,NULL)) notApplicable,
                       COUNT(IF(cacheResult='UNOBSERVED',1,NULL)) cacheUnobserved,
                       COUNT(IF(status='COMPLETED' AND complete AND callCount=0,1,NULL)) withoutCalls,
                       COUNT(IF(status='COMPLETED' AND complete AND callCount=0
                            AND cacheResult IN ('HIT','RECHECK_HIT'),1,NULL)) reusedWithoutCalls,
                       COUNT(IF(status='COMPLETED' AND complete AND callCount=0 AND legacyReuse,1,NULL)) legacyWithoutCalls,
                       COUNT(IF(status='TIMED_OUT',1,NULL)) timedOutRequests
                FROM scoped
                """).params(params).query(Coverage.class).single();
        var byModel = db.sql(scoped + ATTEMPTS + " SELECT model," + ATTEMPT_COUNTS + """
                FROM attempts GROUP BY model WITH ROLLUP
                ORDER BY GROUPING(model) DESC, attempts DESC
                """).params(params).query(Usage.class).list();
        Usage totals = byModel.isEmpty() ? new Usage(null,0,0,0,0,0,0,null,null,null,null,null,0) : byModel.getFirst();
        var days = db.sql(scoped + """
                SELECT dayNumber,COUNT(metrics) observed,COALESCE(SUM(callCount),0) attempts
                FROM scoped GROUP BY dayNumber ORDER BY dayNumber
                """).params(params).query((rs, row) -> new UsageDay(LocalDate.ofEpochDay(rs.getLong("dayNumber")),
                rs.getLong("observed"), rs.getLong("attempts"))).list();
        var latency = db.sql(scoped + ATTEMPTS + """
                , samples AS (
                    SELECT 'REQUEST' metric,totalMillis millis FROM scoped WHERE metrics IS NOT NULL
                    UNION ALL SELECT 'CACHE_REUSE',totalMillis FROM scoped WHERE cacheResult IN ('HIT','RECHECK_HIT')
                    UNION ALL SELECT 'WITH_PROVIDER',totalMillis FROM scoped WHERE callCount>0
                    UNION ALL SELECT 'PROVIDER',millis FROM attempts
                ), ranked AS (
                    SELECT metric,millis,CUME_DIST() OVER(PARTITION BY metric ORDER BY millis) fraction FROM samples
                )
                SELECT metric,COUNT(*) samples,AVG(millis) averageMillis,
                    MIN(IF(fraction>=0.5,millis,NULL)) p50Millis,MIN(IF(fraction>=0.95,millis,NULL)) p95Millis
                FROM ranked GROUP BY metric
                """).params(params).query(Latency.class).list();
        var failures = db.sql(scoped + """
                SELECT CASE WHEN metrics IS NULL THEN 'UNOBSERVED'
                            ELSE COALESCE(NULLIF(failure,'null'),'UNCLASSIFIED') END type, COUNT(*) requests
                FROM scoped WHERE status IN ('FAILED','TIMED_OUT') GROUP BY type ORDER BY type
                """).params(params).query(FailureCount.class).list();
        return new Analytics(coverage, totals, byModel.stream().skip(1).toList(), days, latency, failures);
    }
}
