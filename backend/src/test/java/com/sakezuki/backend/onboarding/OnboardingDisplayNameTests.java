package com.sakezuki.backend.onboarding;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OnboardingDisplayNameTests {
    @Test
    void rejectsInvisibleAndDirectionalCharacters() {
        for (String input : new String[] {null, "", "　", " ", "\u200B", "사케\u202Eabc",
                "\u200D", "사케\u200C", "\u200D酒", "\u0301", "\n사케", "\uD800", "\u3164"})
            assertThrows(IllegalArgumentException.class, () -> OnboardingDisplayName.validate(input));
    }

    @Test
    void preservesVisibleMultilingualAndLiteralText() {
        for (String input : new String[] {"사케 日本 𠮷", "Cafe\u0301", "👩🏽‍🍳", "می‌خواهم", "<script>"})
            assertEquals(input, OnboardingDisplayName.validate(" " + input + " "));
        assertEquals("🍶".repeat(32), OnboardingDisplayName.validate("🍶".repeat(32)));
        assertThrows(IllegalArgumentException.class, () -> OnboardingDisplayName.validate("🍶".repeat(33)));
    }
}
