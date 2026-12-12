package com.sakezuki.backend.credit;

import java.util.List;

public record CreditSummary(long balance, long availableBalance, long legacyBalance, long onboardingFreeBalance,
                            int freeUsedToday, int freeDailyLimit, int freeRemainingToday, Long freeExpiresAtEpoch,
                            long resetsAtEpoch, List<String> eligibleCategories, boolean grantPending,
                            boolean hasExpiredGrant, int recommendationCost, boolean accountPresent,
                            boolean initialBenefitLimited) {
}
