package com.packvium.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {
    @Test
    void keepsIntegersExactAndNeverProducesADouble() {
        List<?> values = (List<?>) JsonReader.parse("[9007199254740993, 92233720368547758070, 1.5, -0]");
        assertEquals(9007199254740993L, values.get(0));
        assertInstanceOf(BigInteger.class, values.get(1));
        assertInstanceOf(BigDecimal.class, values.get(2));
        assertEquals(0L, values.get(3));
    }

    /** F-6: a long fraction is read in linear time as the double it rounds to, as Python reads it. */
    @Test
    void aFractionLongerThanPythonsIntegerLimitIsReadAsTheDoubleItRoundsTo() {
        String huge = "1" + "0".repeat(1 << 20) + ".5";
        String tiny = "0." + "0".repeat(1 << 20) + "1";
        String near = "2." + "4".repeat(JsonReader.LONGEST_EXACT_INTEGER);
        long started = System.nanoTime();
        List<?> values = (List<?>) JsonReader.parse("[" + huge + ",-" + huge + "," + tiny + "," + near + "]");
        assertTrue(System.nanoTime() - started < 5_000_000_000L, "a megabyte fraction took seconds");
        BigDecimal past = new BigDecimal(BigInteger.TEN.pow(JsonReader.LONGEST_EXACT_INTEGER));
        assertEquals(List.of(past, past.negate(), BigDecimal.ZERO, new BigDecimal(2.4444444444444446)), values);
        assertEquals(Double.POSITIVE_INFINITY, ((BigDecimal) values.get(0)).doubleValue());
    }

    /**: past Python's int() limit a literal is not converted, and stays past every bound. */
    @Test
    void anIntegerLongerThanPythonHoldsIsReadAsTheFirstNumberPastThatLength() {
        String exact = "1" + "0".repeat(JsonReader.LONGEST_EXACT_INTEGER - 1);
        String longer = "1" + "0".repeat(5000);
        List<?> values = (List<?>) JsonReader.parse("[" + exact + "," + longer + ",-" + longer + "]");
        BigInteger past = BigInteger.TEN.pow(JsonReader.LONGEST_EXACT_INTEGER);
        assertEquals(List.of(new BigInteger(exact), past, past.negate()), values);
    }

    @Test
    void aMegabyteIntegerIsRefusedByItsSignInLinearTime() {
        String request = "{\"items\":[{\"id\":\"cube\",\"quantity\":%s,\"weight\":\"1000\",\"dimensions\":"
                + "{\"length\":\"100\",\"width\":\"100\",\"height\":\"100\"}}],\"containers\":[{\"id\":\"box\","
                + "\"quantity\":2,\"inner_dimensions\":{\"length\":\"200\",\"width\":\"100\",\"height\":\"200\"}}],"
                + "\"configuration\":{\"solver_profile\":\"fast\"}}";
        String digits = "1" + "0".repeat((1 << 20) - 1);
        for (String sign : List.of("", "-")) {
            long started = System.nanoTime();
            InvalidRequestException refused = assertThrows(InvalidRequestException.class,
                    () -> RequestPacker.pack(JsonReader.parse(String.format(request, sign + digits))));
            assertEquals(List.of(sign.isEmpty() ? "above_maximum" : "below_minimum", "/items/0/quantity"),
                    List.of(refused.reason(), refused.field()));
            assertTrue((System.nanoTime() - started) / 1e9 < 2.0, sign + "1 MB in linear time");
        }
    }

    @Test
    void aRepeatedKeyKeepsItsFirstPositionAndLastValue() {
        Map<?, ?> object = (Map<?, ?>) JsonReader.parse("{\"a\":1,\"b\":2,\"a\":3}");
        assertEquals(List.of("a", "b"), List.copyOf(object.keySet()));
        assertEquals(3L, object.get("a"));
    }

    @Test
    void refusesWhatRfc8259Refuses() {
        for (String invalid : List.of("01", "1.", ".5", "[1,]", "{\"a\" 1}", "\"\u0001\"", "nul", "1 2")) {
            assertThrows(IllegalArgumentException.class, () -> JsonReader.parse(invalid), invalid);
        }
    }

    @Test
    void roundTripsEscapesAndAstralCharacters() {
        String text = "{\"k\":\"a\\\"b\\\\c\\n\\u0001\\ud83d\\ude00\\ud800\"}";
        Object parsed = JsonReader.parse(text);
        assertEquals(parsed, JsonReader.parse(JsonWriter.write(parsed)));
    }

    @Test
    void namesEveryUnsupportedFieldOnceInSortedOrder() {
        UnsupportedFields guard = new UnsupportedFields(List.of("policy"), List.of(), List.of("zeta"), List.of(),
                List.of("convex_hull"));
        Map<?, ?> request = (Map<?, ?>) JsonReader.parse(
                "{\"policy\":{},\"items\":[{\"zeta\":1,\"shape_type\":\"convex_hull\"},{\"zeta\":2}]}");
        UnsupportedFeatureException refusal = assertThrows(UnsupportedFeatureException.class, () -> guard.reject(request));
        assertEquals("unsupported_feature: the Java engine does not yet implement item.shape_type=convex_hull, "
                + "item.zeta, policy; the request was rejected instead of silently ignoring public fields",
                refusal.getMessage());
    }
}
