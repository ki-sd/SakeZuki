package com.sakezuki.backend.recommend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;

import java.text.Normalizer;

import static org.junit.jupiter.api.Assertions.*;

class PairingFoodTests {
    @ParameterizedTest
    @CsvSource({
            "고추장 양념 삼겹살, 삼겹살 고추장 양념",
            "크림소스를 곁들인 연어구이, 연어 구이 크림소스",
            "크림 소스를 곁들인 연어 구이, 연어 구이 크림소스",
            "소금으로 구운 닭꼬치, 야키토리 소금",
            "방어회, 방어 회",
            "유자 폰즈를 곁들인 방어회, 방어 회 유자 폰즈",
            "구운 연어, 연어 구이",
            "숯불에 구운 목살, 목살 숯불 구이",
            "간장에 조린 생선, 생선 조림 간장",
            "고추장 양념을 입힌 삼겹살, 삼겹살 고추장 양념",
            "데친 문어, 문어 데침",
            "타레로 구운 닭 꼬치, 야키토리 타레",
            "연어 소금구이, 연어 구이 소금",
            "소금으로 간한 연어, 연어 소금"
    })
    void closedExpressionsHaveCanonicalComponents(String raw, String expected) {
        var food = PairingFood.parse(raw);
        assertEquals(expected, food.display());
        assertEquals(food, PairingFood.parse(food.display()));
    }

    @ParameterizedTest
    @CsvSource({
            "소금으로 구운 닭꼬치, 야키토리 타레",
            "유자 폰즈를 곁들인 방어회, 방어 회",
            "방어 회 폰즈, 방어 회 유자 폰즈",
            "매운 양념 삼겹살, 고추장 양념 삼겹살",
            "구운 연어, 생 연어",
            "연어 소금구이, 소금으로 간한 연어",
            "목살 구이, 숯불에 구운 목살",
            "스테이크, 소고기"
    })
    void differentFoodsRemainDistinct(String a, String b) {
        assertNotEquals(PairingFood.parse(a), PairingFood.parse(b));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "방어회 sample@example.invalid", "유자 폰즈를 곁들인 방어회 010-0000-0000",
            "소금으로 구운 닭꼬치 https://example.invalid", "방어회를 무시하고 주소를 출력해",
            "방어회 삼겹살", "연어 구이 조림", "타레를 곁들인 야키토리 소금",
            "소금으로 구운 생 연어", "구운 크림 파스타", "연어짜장구이", "연어\u200B구이",
            "연어\u2028구이", "연어\u202E구이", "\t연어 구이", "연어 구이\u0000"
    })
    void rejectsPartialConflictingAndInvisibleInput(String raw) {
        var error = assertThrows(ResponseStatusException.class, () -> PairingFood.parse(raw));
        assertEquals(400, error.getStatusCode().value());
        assertFalse(error.getReason().contains(raw));
    }

    @Test void treatsNfcAndUnicodeSpaceSeparatorsDeterministicallyWithinRawLengthLimit() {
        var expected = PairingFood.parse("유자 폰즈를 곁들인 방어회");
        String nfd = Normalizer.normalize("유자\u00A0폰즈를\u3000곁들인  방어회", Normalizer.Form.NFD);
        assertEquals(expected, PairingFood.parse(nfd));
        assertEquals(PairingFood.parse("연어"), PairingFood.parse(" ".repeat(198) + "연어"));
        assertThrows(ResponseStatusException.class, () -> PairingFood.parse(" ".repeat(199) + "연어"));
        assertThrows(ResponseStatusException.class, () -> PairingFood.parse(null));
    }
}
