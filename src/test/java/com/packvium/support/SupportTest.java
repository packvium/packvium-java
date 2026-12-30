package com.packvium.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.unit.Length;
import com.packvium.unit.Rounding;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SupportTest {
    @Test
    void mulDivIsExactPastTheLongRange() {
        assertEquals(428_571_428_571_428_571L, Arithmetic.mulDiv(3_000_000_000L, 1_000_000_000L, 7));
        assertEquals(1_317_624_576_693_539_401L, Arithmetic.mulDiv(Long.MAX_VALUE, 1, 7));
        assertEquals(Long.MAX_VALUE / 3, Arithmetic.mulDiv(Long.MAX_VALUE, 2, 6));
        assertEquals(2, Arithmetic.mulDivCeil(3, 3, 5));
        assertEquals(0, Arithmetic.mulDivCeil(0, 3, 5));
    }

    @Test
    void sortKeysCompareLikePythonTuples() {
        assertTrue(SortKey.of(1L, "b").compareTo(SortKey.of(1L, "c")) < 0);
        assertTrue(SortKey.of(1L).compareTo(SortKey.of(1L, 0L)) < 0);
        assertTrue(SortKey.of(BigInteger.TEN.pow(30)).compareTo(SortKey.of(Long.MAX_VALUE)) > 0);
        assertTrue(SortKey.of(Double.NEGATIVE_INFINITY).compareTo(SortKey.of(Long.MIN_VALUE)) < 0);
        assertTrue(SortKey.of("￿").compareTo(SortKey.of("😀")) < 0);
    }

    @Test
    void stableSortKeepsInputOrderOnTies() {
        List<String> sorted = StableSorter.sortBy(List.of("b1", "a1", "b2", "a2"),
                value -> SortKey.of(value.substring(0, 1)));
        assertEquals(List.of("a1", "a2", "b1", "b2"), sorted);
    }

    @Test
    void fixedSixRoundsTheExactBinaryValue() {
        assertEquals("0.333333", Formats.fixed6(1.0 / 3));
        assertEquals("1.000000", Formats.fixed6(0.9999995));
        assertEquals("0.000000", Formats.fixed6(0));
    }

    /** {@code str()} of a decoded JSON value, escaping every code point Python will not print. */
    @Test
    void strOfAJsonValueIsPythonsText() {
        assertEquals("None", PythonRepr.str(null));
        assertEquals("text", PythonRepr.str("text"));
        Map<String, Object> vertex = new LinkedHashMap<>();
        vertex.put("x", "0");
        vertex.put("n", 1L);
        assertEquals("[{'x': '0', 'n': 1}, True, 2.5, None]",
                PythonRepr.str(Arrays.asList(vertex, true, new BigDecimal("2.5"), null)));
        assertEquals("['a\\xadb', 'it\\'s\"', \"it's\", '\\u2028', '\\U000e0001', '\\x7f']",
                PythonRepr.str(List.of("a\u00adb", "it's\"", "it's", "\u2028", "\udb40\udc01", "\u007f")));
    }

    /**
     * Past 64 significant digits a whole number reads as 10^64, as the reference reads it, so a
     * million digits cost no quadratic parse.
     */
    @Test
    void longDigitRunsSaturateAtSixtyFourSignificantDigits() {
        assertEquals(BigInteger.valueOf(32_000),
                RationalParser.exactScaled("0".repeat(100) + "2", 16_000, Rounding.NEAREST).magnitude());
        assertEquals(BigInteger.TEN.pow(64).multiply(BigInteger.valueOf(16_000)),
                RationalParser.exactScaled("7".repeat(1_000_000), 16_000, Rounding.NEAREST).magnitude());
    }

    /** Capping each side at 64 digits before the division read 5 mm as 1 mm. */
    @Test
    void aFractionWithLongSidesIsReadAsItsValue() {
        assertEquals(32_000, Length.parse(fraction("2", 63, "1", 63)).ticks());
        assertEquals(80_000, Length.parse(fraction("5", 64, "1", 64)).ticks());
        assertEquals(32_000, Length.parse(fraction("2", 70, "1", 70)).ticks());
        assertEquals(50_000, Length.parse(fraction("5", 64, "1", 60) + " ticks").ticks());
        assertEquals(0, Length.parse(fraction("9", 59, "9", 64)).ticks());
        assertEquals(24_000, Length.parse("1 " + fraction("1", 70, "2", 70)).ticks());
        assertEquals(2, Length.parse(fraction("15", 70, "1", 71) + " ticks").ticks());
        assertEquals(32_000, Length.parse(fraction("2", 4299, "1", 4299)).ticks());
        assertEquals(0, Length.parse(fraction("1", 0, "1", 5000)).ticks());
        assertEquals(0, Length.parse(fraction("0", 0, "1", 5000)).ticks());
        for (String text : List.of(fraction("2", 4300, "1", 4300), "1 " + fraction("1", 4300, "2", 4300))) {
            assertThrows(ObjectRefusal.class, () -> Length.parse(text));
        }
    }

    private static String fraction(String top, int topZeros, String bottom, int bottomZeros) {
        return top + "0".repeat(topZeros) + "/" + bottom + "0".repeat(bottomZeros);
    }
}
