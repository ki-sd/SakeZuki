package com.sakezuki.backend.recommend.observation;

import com.sakezuki.backend.credit.CreditProperties;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
@Slf4j
public class ObservationStore {
    private final JdbcClient db;
    private final ObjectMapper json;
    private final Clock clock;
    private final CreditProperties properties;

    public void save(String requestId, RecommendationObservation.Metrics metrics) {
        try {
            // 추천과 정산이 끝난 뒤 수행하는 한 건의 best-effort INSERT. 기존 기록은 중복 실행으로 덮지 않는다.
            db.sql("""
                    INSERT INTO RECOMMEND_OBSERVATION(request_id,expires_at_epoch,metrics)
                    SELECT q.id,COALESCE(q.expires_at_epoch,q.created_at_epoch+?),?
                    FROM RECOMMEND_REQUEST q JOIN MEMBER m ON m.no=q.member_no
                    WHERE q.id=? AND q.status IN ('COMPLETED','FAILED') AND m.status<>'WITHDRAWN'
                    ON DUPLICATE KEY UPDATE request_id=RECOMMEND_OBSERVATION.request_id
                    """).params(properties.getHistoryRetention().toSeconds(), json.writeValueAsString(metrics), requestId).update();
        } catch (RuntimeException failure) {
            log.warn("추천 관측 저장 생략: {}", failure.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void purge() {
        try {
            db.sql("""
                    DELETE FROM RECOMMEND_OBSERVATION WHERE expires_at_epoch<=?
                    ORDER BY expires_at_epoch LIMIT 250
                    """).param(clock.instant().getEpochSecond()).update();
            db.sql("""
                    DELETE FROM RECOMMEND_OBSERVATION o WHERE EXISTS (
                        SELECT 1 FROM RECOMMEND_REQUEST q JOIN MEMBER m ON m.no=q.member_no
                        WHERE q.id=o.request_id AND m.status='WITHDRAWN'
                    ) LIMIT 250
                    """).update();
        } catch (RuntimeException failure) {
            log.warn("추천 관측 정리 지연: {}", failure.getClass().getSimpleName());
        }
    }
}
