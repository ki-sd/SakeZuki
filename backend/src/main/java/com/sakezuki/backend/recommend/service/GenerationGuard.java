package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.credit.CreditProperties;
import com.sakezuki.backend.recommend.observation.RecommendationObservation;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

@Component
public class GenerationGuard {
    private final CreditProperties properties;
    private final @org.jspecify.annotations.Nullable SharedGenerationBudget shared;
    private final ReentrantLock lock = new ReentrantLock();
    private LocalDate date = LocalDate.now(ZoneOffset.UTC);
    private int attempts;

    @org.springframework.beans.factory.annotation.Autowired
    GenerationGuard(CreditProperties properties, @org.jspecify.annotations.Nullable SharedGenerationBudget shared) {
        this.properties = properties;
        this.shared = shared;
    }

    public GenerationGuard(CreditProperties properties) {
        this(properties, null);
    }

    // 구버전 캐시가 수정 직후 옛 정보로 다시 채워지지 않도록 커밋까지 생성과 직렬화한다.
    public void editCatalog(Runnable edit) {
        if (shared != null) {
            shared.editCatalog(edit);
            return;
        }
        if (!lock.tryLock()) throw catalogBusy();
        try { edit.run(); }
        finally { lock.unlock(); }
    }

    static ResponseStatusException catalogBusy() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "추천 생성 또는 다른 수정이 진행 중입니다.");
    }

    static ResponseStatusException generationRejected(String message) {
        RecommendationObservation.failure(RecommendationObservation.Failure.GENERATION_BUSY);
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
    }

    public <T> T generate(Supplier<T> cached, Supplier<T> generate) {
        if (shared != null) return shared.generate(cached, generate);
        if (!lock.tryLock()) throw generationRejected("추천 생성이 혼잡합니다. 잠시 후 다시 시도해 주세요.");
        try {
            // 대기 중 다른 요청이 저장한 캐시는 다시 사용한다. 캐시 조회 자체는 일일 생성 한도를 소비하지 않는다.
            T existing = cached.get();
            if (existing != null) return existing;
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            if (!date.equals(today)) { date = today; attempts = 0; }
            if (attempts >= properties.getDailyGenerationLimit())
                throw generationRejected("오늘의 추천 생성 한도에 도달했습니다. 잠시 후 다시 이용해 주세요.");
            attempts++;
            // 실패도 사업자 비용이 발생할 수 있어 생성 시도 한도에 포함한다. 사용자 예약은 별도로 환불한다.
            return generate.get();
        } finally { lock.unlock(); }
    }
}
