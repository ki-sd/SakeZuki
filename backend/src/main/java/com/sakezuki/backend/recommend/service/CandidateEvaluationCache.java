package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.SakeRecommendCondition;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Repository
class CandidateEvaluationCache {
    record Evaluation(SakeRecommendCondition analysis,List<CandidateRanker.Rated> candidates) {}
    record Row(String generation,long expires,String payload) {}

    private final JdbcClient sql;
    private final ObjectMapper json;
    private final Clock clock;
    private final CandidateRecommendationPolicy policy;

    CandidateEvaluationCache(JdbcClient sql,ObjectMapper json,Clock clock,CandidateRecommendationPolicy policy) {
        this.sql=sql;
        this.json=json;
        this.clock=clock;
        this.policy=policy;
    }

    Row read(String key) {
        return sql.sql("""
                SELECT generation,expires_at,payload FROM RECOMMEND_CANDIDATE_EVALUATION
                WHERE evaluation_namespace=? AND food_key=?
                """).params(policy.namespace(),key)
                .query((rs,row)->new Row(rs.getString(1),rs.getLong(2),rs.getString(3))).optional().orElse(null);
    }

    Evaluation fresh(Row row) {
        if (row==null || row.expires()<=now() || row.payload()==null) return null;
        try { return json.readValue(row.payload(),Evaluation.class); }
        catch (tools.jackson.core.JacksonException invalid) { return null; }
    }

    String claim(String key,PairingFood food,Row observed) {
        String generation=UUID.randomUUID().toString();
        long until=now()+900;
        // 잠금을 잃은 작업이 다른 작업의 최신 세대를 선점하지 못하도록 관찰한 세대만 바꾼다.
        int changed=observed==null ? sql.sql("""
                INSERT IGNORE INTO RECOMMEND_CANDIDATE_EVALUATION
                (evaluation_namespace,food_key,generation,food_label,model,prompt_version,retrieval_version,expires_at)
                VALUES (?,?,?,?,?,?,?,?)
                """).params(policy.namespace(),key,generation,food.display(),policy.model(),
                        CandidateRecommendationPolicy.PROMPTS,CandidateRecommendationPolicy.RETRIEVAL,until).update()
                : sql.sql("""
                UPDATE RECOMMEND_CANDIDATE_EVALUATION SET generation=?,payload=NULL,generated_at=NULL,expires_at=?
                WHERE evaluation_namespace=? AND food_key=? AND generation=?
                """).params(generation,until,policy.namespace(),key,observed.generation()).update();
        if (changed!=1) throw changed();
        return generation;
    }

    void publish(String key,String generation,Evaluation evaluation) {
        long now=now();
        String payload=json.writeValueAsString(evaluation);
        try {
            if (sql.sql("""
                    UPDATE RECOMMEND_CANDIDATE_EVALUATION SET payload=?,generated_at=?,expires_at=?
                    WHERE evaluation_namespace=? AND food_key=? AND generation=? AND payload IS NULL AND expires_at>?
                    """).params(payload,now,policy.expires(now,key),policy.namespace(),key,generation,now).update()!=1)
                throw changed();
        } catch (org.springframework.dao.DataAccessException error) {
            // 커밋 응답만 유실됐다면 같은 세대의 발행을 확인한 뒤 정상 완료한다.
            try {
                var current=read(key);
                if (current!=null && generation.equals(current.generation()) && fresh(current)!=null) return;
            } catch (org.springframework.dao.DataAccessException recovery) {
                error.addSuppressed(recovery);
            }
            throw error;
        }
    }

    @Scheduled(fixedDelay=600_000,initialDelay=600_000)
    void purgeExpired() {
        if (policy.enabled()) sql.sql("""
                DELETE FROM RECOMMEND_CANDIDATE_EVALUATION WHERE expires_at<=? ORDER BY expires_at LIMIT 250
                """).param(now()).update();
    }

    private long now() { return clock.instant().getEpochSecond(); }

    private static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"추천 후보가 갱신되었습니다. 다시 시도해 주세요.");
    }
}
