package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.CandidateAssessment;
import com.sakezuki.backend.recommend.dto.SakeRecommendCondition;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.List;
import java.util.UUID;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class CandidateEvaluationCacheMySqlTests {
    @Test void expiredGenerationNeverOverwritesAnotherSlotsPublishedEvaluation() {
        var url=System.getenv("AUTH_TEST_JDBC_URL");
        assertTrue(url!=null && url.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"));
        var source=new DriverManagerDataSource(url,System.getenv("AUTH_TEST_DB_USER"),System.getenv("AUTH_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var sql=JdbcClient.create(source);
        var json=JsonMapper.builder().build();
        var policy=new CandidateRecommendationPolicy(true,false,Duration.ofDays(7),1,"generation-fixture","0.4");
        Instant start=Instant.parse("2026-01-02T00:00:00Z");
        var blue=new CandidateEvaluationCache(sql,json,Clock.fixed(start,ZoneOffset.UTC),policy);
        var green=new CandidateEvaluationCache(sql,json,Clock.fixed(start.plusSeconds(901),ZoneOffset.UTC),policy);
        String key=CandidateRecommendationPolicy.digest(UUID.randomUUID().toString());
        var food=PairingFood.parse("생선구이");
        try {
            var first=blue.claim(key,food,null);
            assertNull(blue.fresh(blue.read(key)));
            assertThrows(ResponseStatusException.class,()->green.claim(key,food,null));
            var next=green.claim(key,food,green.read(key));
            var evaluation=new CandidateEvaluationCache.Evaluation(new SakeRecommendCondition(),
                    LongStream.rangeClosed(1,3).mapToObj(id->new CandidateRanker.Rated(new CandidateAssessment(id,
                            CandidateAssessment.Grade.GOOD,(int)id,CandidateAssessment.Reason.TEXTURE,List.of()),"fixture")).toList());
            green.publish(key,next,evaluation);
            assertThrows(ResponseStatusException.class,()->blue.publish(key,first,evaluation));
            assertEquals(next,blue.read(key).generation());
            assertEquals(3,blue.fresh(blue.read(key)).candidates().size());
        } finally {
            sql.sql("DELETE FROM RECOMMEND_CANDIDATE_EVALUATION WHERE evaluation_namespace=? AND food_key=?")
                    .params(policy.namespace(),key).update();
        }
    }
}
