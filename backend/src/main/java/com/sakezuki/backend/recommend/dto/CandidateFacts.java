package com.sakezuki.backend.recommend.dto;

import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;

import java.math.BigDecimal;
import java.util.List;

public record CandidateFacts(long sakeNo, String sakeType, BigDecimal meterMin, BigDecimal meterMax,
        BigDecimal acidityMin, BigDecimal acidityMax, BigDecimal polishingMin, BigDecimal polishingMax, String sourceFingerprint) {
    public static final List<String> TYPES=List.of("純米吟醸酒","純米酒","純米大吟醸酒","大吟醸酒","吟醸酒","本醸造酒",
            "特別純米酒","普通酒","特別本醸造酒","原酒","生原酒","スパークリング","古酒","リキュール","純米生原酒","貴醸酒","本吟醸酒");

    public enum Evidence { STYLE, METER, ACIDITY, POLISHING }

    public String style() { return sakeType!=null && TYPES.contains(sakeType) ? sakeType : ""; }
    public SakeTasteEvidence taste() { return new SakeTasteEvidence(sakeNo,meterMin,meterMax,acidityMin,acidityMax); }

    public boolean has(Evidence evidence) {
        return switch(evidence) {
            case STYLE -> !style().isEmpty();
            case METER -> valid(meterMin,meterMax);
            case ACIDITY -> valid(acidityMin,acidityMax) && acidityMin.signum()>0;
            case POLISHING -> valid(polishingMin,polishingMax) && polishingMin.signum()>0
                    && polishingMax.compareTo(BigDecimal.valueOf(100))<=0;
        };
    }

    private static boolean valid(BigDecimal min,BigDecimal max) {
        return min!=null && max!=null && min.compareTo(max)<=0;
    }

    public String describe(Evidence evidence) {
        if (!has(evidence)) return "";
        return switch(evidence) {
            case STYLE -> style();
            case METER -> range(meterMin,meterMax);
            case ACIDITY -> range(acidityMin,acidityMax);
            case POLISHING -> range(polishingMin,polishingMax);
        };
    }

    private static String range(BigDecimal min,BigDecimal max) {
        String lower=min.stripTrailingZeros().toPlainString();
        return min.compareTo(max)==0 ? lower : lower+"~"+max.stripTrailingZeros().toPlainString();
    }

    public String fingerprint() {
        // AI에 제공한 정규화 근거와 동일한 필드로만 지문을 만든다.
        return CandidateRecommendationPolicy.digest(sakeNo+"\n"+style()+"\n"+describe(Evidence.METER)+"\n"
                +describe(Evidence.ACIDITY)+"\n"+describe(Evidence.POLISHING)+"\n"+sourceFingerprint);
    }

    public String promptLine() {
        return "%d | 종류=%s | 일본주도=%s | 산도=%s | 정미보합=%s".formatted(sakeNo,style(),
                describe(Evidence.METER),describe(Evidence.ACIDITY),describe(Evidence.POLISHING));
    }
}
