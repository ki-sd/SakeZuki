package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.onboarding.OnboardingService.Taste;
import com.sakezuki.backend.recommend.dto.SakeTasteEvidence;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;
import org.springframework.util.ConcurrentLruCache;

@Component
class PersonalizedSakeOrder {
    private static final String NAMESPACE = "sake-food/ko/personalized-v1";
    private static final BigDecimal SWEET_METER = new BigDecimal("-4.0");
    private static final BigDecimal DRY_METER = new BigDecimal("5.0");
    private static final BigDecimal SWEET_ACIDITY_MAX = new BigDecimal("1.6");
    private static final BigDecimal DRY_ACIDITY_MAX = new BigDecimal("2.0");
    private static final BigDecimal DRY_ACIDITY_MIN = new BigDecimal("1.3");

    // The shared cache stores a single local ordering decision, with no profile or generated text.
    private record Key(String namespace, String conditionHash, Taste taste, SakeTasteEvidence second, SakeTasteEvidence third) {}
    private final ConcurrentLruCache<Key, Boolean> decisions = new ConcurrentLruCache<>(512,
            key -> hasEvidence(key.second()) && hasEvidence(key.third())
                    && matches(key.third(), key.taste()) && !matches(key.second(), key.taste()));

    boolean promoteThird(String conditionHash, Taste taste, SakeTasteEvidence second, SakeTasteEvidence third) {
        return decisions.get(new Key(NAMESPACE, conditionHash, taste, second, third));
    }

    private static boolean hasEvidence(SakeTasteEvidence evidence) {
        if (evidence == null) return false;
        return evidence.meterMin() != null && evidence.meterMax() != null
                && evidence.acidityMin() != null && evidence.acidityMax() != null
                && evidence.meterMin().compareTo(evidence.meterMax()) <= 0
                && evidence.acidityMin().compareTo(evidence.acidityMax()) <= 0
                && evidence.acidityMin().signum() > 0;
    }

    private static boolean matches(SakeTasteEvidence evidence, Taste taste) {
        var meterMin = evidence.meterMin();
        var meterMax = evidence.meterMax();
        var acidityMin = evidence.acidityMin();
        var acidityMax = evidence.acidityMax();
        return switch (taste) {
            case SWEET -> meterMax.compareTo(SWEET_METER) <= 0 && acidityMax.compareTo(SWEET_ACIDITY_MAX) <= 0;
            case DRY -> meterMin.compareTo(DRY_METER) >= 0 && acidityMin.compareTo(DRY_ACIDITY_MIN) >= 0
                    && acidityMax.compareTo(DRY_ACIDITY_MAX) <= 0;
            default -> false;
        };
    }
}
