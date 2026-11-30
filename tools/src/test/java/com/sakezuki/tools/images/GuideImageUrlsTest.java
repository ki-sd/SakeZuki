package com.sakezuki.tools.images;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class GuideImageUrlsTest {
    private static final String LEGACY = "https://sake-guide.com/images/sake/main/big_";
    private static final String NEW = "https://sake-guide.com/img/w=";

    @Test
    void keepsCaseAndRemovesOnlyFirstBigPrefix() {
        var candidates = GuideImageUrls.candidates(URI.create(LEGACY + "big_Label-1.PNG"), 42);
        assertEquals(URI.create(NEW + "800/products/42/big_Label-1.PNG"), candidates.preferred());
        assertEquals(URI.create(NEW + "400/products/42/big_Label-1.PNG"), candidates.fallback());
        assertThrows(IllegalArgumentException.class, () -> GuideImageUrls.candidates(URI.create(LEGACY + "a.jpg"), 0));
        assertThrows(IllegalArgumentException.class, () -> GuideImageUrls.candidates(URI.create(LEGACY + "a.jpg"), -1));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://sake-guide.com/images/sake/main/big_a.jpg",
            "https://sake-guide.com.example.invalid/images/sake/main/big_a.jpg",
            "https://user@sake-guide.com/images/sake/main/big_a.jpg",
            "https://sake-guide.com:443/images/sake/main/big_a.jpg",
            "https://sake-guide.com/images/sake/main/big_a.jpg?size=1",
            "https://sake-guide.com/images/sake/main/big_a.jpg#image",
            "https://sake-guide.com/images/sake/main/big_%252e%252e.jpg",
            "https://sake-guide.com/images/sake/main/big_%2fa.jpg",
            "https://sake-guide.com/images/sake/main/../main/big_a.jpg",
            "https://sake-guide.com/images/sake/main/big_.jpg",
            "https://sake-guide.com/images/sake/main/a.jpg",
            "https:///images/sake/main/big_a.jpg"
    })
    void rejectsWrongOriginOrAmbiguousPath(String input) {
        assertThrows(IllegalArgumentException.class, () -> GuideImageUrls.candidates(URI.create(input), 1));
    }

    @Test
    void allRealV2SeedUrlsConvertWithNoCandidateCollisions() throws Exception {
        // V2 has one bulk INSERT per table. Consume quoted SQL strings as a whole, including escaped quotes.
        String field = "(?:'(?:\\\\.|''|[^'\\\\])*'|NULL|[-.0-9]+)";
        var row = Pattern.compile("\\(([0-9]+),([0-9]+),(?:" + field + ",){14}(" + field + "),(?:"
                + field + ",){2}" + field + "\\)");
        String prefix = "INSERT INTO " + (char) 96 + "SAKE" + (char) 96;
        Path seed = Path.of("../backend/src/main/resources/db/migration/V2__initial_seed.sql");
        var examples = Map.of(5681L, "d20230919mfj8b6181328882089.jpg",
                6917L, "d20230615dnlg7k214605697583.jpg", 346L, "d202202046ijp6z083953635220.png");
        var preferredUrls = new HashSet<URI>();
        var fallbackUrls = new HashSet<URI>();
        var verifiedExamples = new HashSet<Long>();
        int total = 0, withUrl = 0, jpg = 0, png = 0;
        try (var lines = Files.lines(seed)) {
            for (String line : lines.filter(value -> value.startsWith(prefix)).toList()) {
                var tuples = row.matcher(line);
                while (tuples.find()) {
                    total++;
                    String value = tuples.group(3);
                    if (value.equals("NULL")) continue;
                    withUrl++;
                    long id = Long.parseLong(tuples.group(2));
                    var candidates = GuideImageUrls.candidates(URI.create(value.substring(1, value.length() - 1)), id);
                    assertTrue(preferredUrls.add(candidates.preferred()));
                    assertTrue(fallbackUrls.add(candidates.fallback()));
                    if (value.endsWith(".jpg'")) jpg++;
                    if (value.endsWith(".png'")) png++;
                    if (examples.containsKey(id)) {
                        assertEquals(URI.create(NEW + "800/products/" + id + "/" + examples.get(id)), candidates.preferred());
                        assertEquals(URI.create(NEW + "400/products/" + id + "/" + examples.get(id)), candidates.fallback());
                        verifiedExamples.add(id);
                    }
                }
            }
        }
        assertEquals(10_337, total);
        assertEquals(4_037, withUrl);
        assertEquals(3_880, jpg);
        assertEquals(157, png);
        assertEquals(examples.keySet(), verifiedExamples);
    }
}
