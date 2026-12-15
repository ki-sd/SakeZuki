package com.sakezuki.backend.recommend.dto;

import java.math.BigDecimal;

public record CandidateSnapshot(long sakeNo, String sakeType, BigDecimal meterMin, BigDecimal meterMax,
        BigDecimal acidityMin, BigDecimal acidityMax, BigDecimal polishingMin, BigDecimal polishingMax,
        String sourceFingerprint, String nameKo, String nameJa, String imageUrl, String prefecture,
        String polishingRatio, String acidity, String alcoholPercentage, String breweryNameKo) {

    public CandidateFacts facts() {
        return new CandidateFacts(sakeNo, sakeType, meterMin, meterMax, acidityMin, acidityMax,
                polishingMin, polishingMax, sourceFingerprint);
    }

    public RecommendedSakeResponse display(String reason) {
        return RecommendedSakeResponse.builder().no(sakeNo).sakeType(sakeType).nameKo(nameKo).nameJa(nameJa)
                .imageUrl(imageUrl).prefecture(prefecture).polishingRatio(polishingRatio).acidity(acidity)
                .alcoholPercentage(alcoholPercentage).breweryNameKo(breweryNameKo).reason(reason).build();
    }
}
