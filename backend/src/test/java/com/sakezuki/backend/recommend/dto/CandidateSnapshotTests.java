package com.sakezuki.backend.recommend.dto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class CandidateSnapshotTests {
    @Test void keepsTheExistingFactsAndDisplaysTheirOwnFields() {
        var meter = new BigDecimal("-6.0");
        var acidity = new BigDecimal("1.4");
        var polishing = new BigDecimal("55.0");
        var snapshot = new CandidateSnapshot(12, "純米酒", meter, meter, acidity, acidity, polishing, polishing,
                "source-hash", "한글명", "日本語名", "/api/images/sakes/12", "지역", "55%", "1.4", "15.0", "양조장");
        var expected = new CandidateFacts(12, "純米酒", meter, meter, acidity, acidity, polishing, polishing, "source-hash");
        assertEquals(expected, snapshot.facts());
        assertEquals(expected.fingerprint(), snapshot.facts().fingerprint());
        var display = snapshot.display("같은 조회의 추천 이유");
        assertAll(
                () -> assertEquals(12L, display.getNo()),
                () -> assertEquals("純米酒", display.getSakeType()),
                () -> assertEquals("한글명", display.getNameKo()),
                () -> assertEquals("日本語名", display.getNameJa()),
                () -> assertEquals("/api/images/sakes/12", display.getImageUrl()),
                () -> assertEquals("지역", display.getPrefecture()),
                () -> assertEquals("55%", display.getPolishingRatio()),
                () -> assertEquals("1.4", display.getAcidity()),
                () -> assertEquals("15.0", display.getAlcoholPercentage()),
                () -> assertEquals("양조장", display.getBreweryNameKo()),
                () -> assertEquals("같은 조회의 추천 이유", display.getReason())
        );
    }
}
