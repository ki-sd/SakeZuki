package com.sakezuki.tools.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

class CatalogImageExecutionTest {
    @ParameterizedTest
    @ValueSource(ints = {1, 17, 1187, 1188, 4037})
    void parsesDescendingIdsWithoutRecursion(int count) {
        var expected = LongStream.rangeClosed(1, count).map(i -> count + 1L - i).boxed().toList();
        var parsed = CatalogImageExecution.parseScope(join(expected));
        assertEquals(expected, parsed);
        assertEquals(expected.reversed(), new CatalogExecutionPlan(null, parsed).scope());
    }

    @Test
    void acceptsTheMaximumCountWithAllIdsNineteenDigitsLong() {
        var expected = LongStream.range(0, 4037).map(i -> Long.MAX_VALUE - i).boxed().toList();
        assertEquals(80_739, join(expected).length());
        assertEquals(expected, CatalogImageExecution.parseScope(join(expected)));
        assertEquals(List.of(1L, Long.MAX_VALUE), CatalogImageExecution.parseScope("1,9223372036854775807"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",", ",1", "1,", "1,,2", "1;2", "1 2", "1, 2", "1,2\n",
            "0", "01", "-1", "+1", "1.0", "1a", "１", "1٢"})
    void rejectsMalformedScope(String scope) {
        assertThrows(IllegalArgumentException.class, () -> CatalogImageExecution.parseScope(scope));
    }

    @Test
    void preservesDuplicateCountAndRangeRejection() {
        var duplicates = CatalogImageExecution.parseScope("3,1,3");
        assertEquals(List.of(3L, 1L, 3L), duplicates);
        assertThrows(IllegalArgumentException.class, () -> new CatalogExecutionPlan(null, duplicates));
        var excessive = CatalogImageExecution.parseScope(join(LongStream.rangeClosed(1, 4038).boxed().toList()));
        assertThrows(IllegalArgumentException.class, () -> new CatalogExecutionPlan(null, excessive));
        assertThrows(NumberFormatException.class, () -> CatalogImageExecution.parseScope("9223372036854775808"));
        var atLimit = "1".repeat(81_000);
        assertThrows(NumberFormatException.class, () -> CatalogImageExecution.parseScope(atLimit));
        assertThrowsExactly(IllegalArgumentException.class, () -> CatalogImageExecution.parseScope(atLimit + "1"));
    }

    private static String join(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }
}
