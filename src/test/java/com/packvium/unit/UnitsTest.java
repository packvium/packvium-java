package com.packvium.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.packvium.support.ObjectRefusal;
import com.packvium.support.Rational;
import com.packvium.support.RationalParser;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

/** Expected values were produced by the Python reference engine at tag v1.0.0. */
class UnitsTest {
    /** A null unit is no code at all: an unknown unit, as the JSON path refuses it, not a crash. */
    @Test
    void aNullUnitIsAnUnknownUnit() {
        ObjectRefusal length = assertThrows(ObjectRefusal.class, () -> Length.of(1L, null, Rounding.NEAREST));
        assertEquals(List.of("invalid_unit", "unsupported length unit: None"),
                List.of(length.reason(), length.getMessage()));
        ObjectRefusal weight = assertThrows(ObjectRefusal.class, () -> Weight.of(1L, null, Rounding.NEAREST));
        assertEquals("invalid_unit", weight.reason());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "12 3/8 in|NEAREST|5029200",
        "3/16|NEAREST|3000",
        "1.123456789012345678|FLOOR|17975",
        "1.123456789012345678|CEIL|17976",
        "1.123456789012345678|NEAREST|17975",
        "10cm|NEAREST|1600000",
        "5 inches|NEAREST|2032000",
        "2 ft|NEAREST|9753600",
        "7.5|NEAREST|120000",
        "100 ticks|NEAREST|100",
        "0.0000001|FLOOR|0",
        "0.0000001|CEIL|1",
        "0.0000001|NEAREST|0",
        "1/3|FLOOR|5333",
        "1/3|CEIL|5334",
        "1/3|NEAREST|5333",
    })
    void parsesLengthsLikeTheReference(String written, Rounding rounding, long ticks) {
        assertEquals(ticks, Length.parse(written, "mm", rounding).ticks());
    }

    @Test
    void readsDigitsPastALongExactlyWhenTheTicksFit() {
        assertEquals(19_753L, Length.parse("123456789012345678901234567890/100000000000000000000000000000", "mm")
                .ticks());
        assertEquals(16_000L, Length.parse("100000000000000000000/100000000000000000000 mm", "m").ticks());
        // The sign is the rounded tick count's: a negative amount that rounds to no tick is zero.
        assertEquals(0L, Length.parse("-1/100000000000000000000", "mm").ticks());
        assertEquals(0L, Length.parse("-1/" + "9".repeat(40), "mm").ticks());
        ObjectRefusal negative = assertThrows(ObjectRefusal.class,
                () -> Length.parse("-100000000000000000000/3", "mm"));
        assertEquals("negative_measure", negative.reason());
        IllegalArgumentException vast = assertThrows(IllegalArgumentException.class,
                () -> Length.parse("100000000000000000000/3", "mm"));
        assertEquals("Scaled unit value exceeds integer range", vast.getMessage());
    }

    @Test
    void takesTheSignFromTheWrittenText() {
        assertThrows(IllegalArgumentException.class, () -> Length.parse("-0 1/2", "mm"));
    }

    @Test
    void readsTheObjectSpelling() {
        assertEquals(2032000, Length.parse(Map.of("value", "5", "unit", "in"), "mm").ticks());
        assertEquals(80000, Length.parse(Map.of("value", 5L), "mm").ticks());
    }

    @Test
    void rejectsFloatInput() {
        assertThrows(IllegalArgumentException.class, () -> Length.parse(1.5d, "mm"));
    }

    /** A fraction inside a measure object is refused as it is bare; a whole one is exact. */
    @Test
    void rejectsAFractionalFloatInsideAMeasureObject() {
        assertEquals("float measure input is intentionally rejected; use a decimal string",
                assertThrows(IllegalArgumentException.class,
                        () -> Length.parse(Map.of("value", 1.2d, "unit", "mm"), "mm")).getMessage());
        assertThrows(IllegalArgumentException.class, () -> Weight.parse(Map.of("value", 1.2d), "g"));
        assertThrows(IllegalArgumentException.class,
                () -> Weight.parse(Map.of("value", new BigDecimal("1.2"), "unit", "kg"), "g"));
        assertEquals(Length.parse(Map.of("value", 100L), "mm"), Length.parse(Map.of("value", 100.0d), "mm"));
        assertEquals(Weight.parse(Map.of("value", 2L, "unit", "kg"), "g"),
                Weight.parse(Map.of("value", 2.0d, "unit", "kg"), "g"));
    }

    /** Integer parsing stays exact past 64 bits or is refused, never wrapped. */
    @Test
    void refusesWholeNumbersPastTheTickRange() {
        for (String text : List.of("99999999999999999999", "-99999999999999999999", "9223372036854775807 1/2",
                "9223372036854775807.5")) {
            assertThrows(IllegalArgumentException.class, () -> RationalParser.parse(text), text);
        }
        assertThrows(IllegalArgumentException.class,
                () -> RationalParser.scaled("99999999999999999999", 1, Rounding.NEAREST));
        assertThrows(IllegalArgumentException.class, () -> RationalParser.scaled(Long.MIN_VALUE, 1, Rounding.NEAREST));
        assertEquals(new Rational(Long.MIN_VALUE, 1), RationalParser.parse("-9223372036854775808/1"));
        assertEquals("1", RationalParser.decimalString(999_999_999, 1_000_000_000, 8));
        assertEquals("-1", RationalParser.decimalString(-999_999_999, 1_000_000_000, 8));
        assertEquals("2", RationalParser.decimalString(3, 2, 0));
        assertEquals("2", RationalParser.decimalString(5, 2, 0));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "1|in|0.00000246",
        "1219201|in|3.00000246",
        "5|mm|0.0003125",
        "8|mm|0.0005",
        "24|mm|0.0015",
        "120000|cm|0.75",
        "123456789|ft|25.31512242",
        "0|mm|0",
    })
    void rendersLengthDecimalsLikeTheReference(long ticks, String unit, String expected) {
        assertEquals(expected, new Length(ticks).decimal(unit));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "1.5 kg|12000000000",
        "3 lb|10886216880",
        "2oz|453592370",
        "250 mg|2000000",
        "1/3 g|2666667",
    })
    void parsesWeightsLikeTheReference(String written, long ticks) {
        assertEquals(ticks, Weight.parse(written, "g").ticks());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "1|kg|0",
        "3628738960|lb|1",
        "5|oz|0.00000002",
        "4|mg|0.0005",
        "12|mg|0.0015",
    })
    void rendersWeightDecimalsLikeTheReference(long ticks, String unit, String expected) {
        assertEquals(expected, new Weight(ticks).decimal(unit));
    }

    /**
     * Only the six ASCII spaces are padding, on a value, before a unit suffix and on a unit code; a
     * no-break space reads as a space after the trim, so it may only separate a mixed fraction's
     * parts. Python's verdict on each spelling.
     */
    @Test
    void trimsOnlyTheSixAsciiSpaces() {
        assertEquals(1_600_000L, Length.parse(" \t\n\r\f\u000B100\u000B\f\r\n\t ", "mm").ticks());
        assertEquals(1_600_000L, Length.parse("100\f mm", "m").ticks());
        assertEquals(1_600_000L, Length.parse(Map.of("value", "100", "unit", "\fmm\u000B"), "m").ticks());
        assertEquals(200_000L, Length.parse("12\u00a01/2", "mm").ticks());
        for (String padded : List.of("\u00a0100", "100\u00a0", "\u00a0100\u00a0", "100\u00a0mm", "\u2003100",
                "100\u0085", "\u001c100", "100\u0000", "100 kg")) {
            ObjectRefusal refused = assertThrows(ObjectRefusal.class, () -> Length.parse(padded, "mm"), padded);
            assertEquals("wrong_type", refused.reason());
        }
        assertThrows(ObjectRefusal.class, () -> Weight.parse("100 mm", "g"));
        assertThrows(ObjectRefusal.class, () -> Length.parse(Map.of("value", "1", "unit", "\u00a0mm"), "mm"));
    }

    /** Python lower-cases a unit code with Unicode rules, under which the Kelvin sign is a k. */
    @Test
    void keysTheKelvinSignAsK() {
        assertEquals(Weight.TICKS_PER_KG, Weight.parse(Map.of("value", "1", "unit", "\u212Ag"), "g").ticks());
        assertThrows(ObjectRefusal.class, () -> Weight.parse("1 \u212Ag", "g"));
    }

    /** Cancelling against the unit's multiplier never shrinks the value the exact path re-reads. */
    @Test
    void readsAFractionPastALongAgainstTheWholeMultiplier() {
        assertEquals(38_100L * Length.TICKS_PER_MM,
                Length.parse("1500000000000000000/1000000000000000 in", "mm").ticks());
        assertEquals(Length.parse("1" + "1".repeat(29) + "/" + "1".repeat(29), "mm").ticks(),
                10L * Length.TICKS_PER_MM);
    }

    @Test
    void refusesUnknownUnits() {
        assertThrows(IllegalArgumentException.class, () -> Length.of("1", "yd", Rounding.NEAREST));
        assertThrows(IllegalArgumentException.class, () -> Weight.of("1", "st", Rounding.NEAREST));
    }
}
