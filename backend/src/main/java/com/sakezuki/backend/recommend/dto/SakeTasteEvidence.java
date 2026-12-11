package com.sakezuki.backend.recommend.dto;

import java.math.BigDecimal;

public record SakeTasteEvidence(long sakeNo, BigDecimal meterMin, BigDecimal meterMax,
                               BigDecimal acidityMin, BigDecimal acidityMax) {}
