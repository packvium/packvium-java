package com.packvium.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.packvium.serialization.JsonReader;
import com.packvium.serialization.JsonWriter;
import com.packvium.serialization.RequestPacker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * A caller who builds a request out of Java's own number types gets the answer the same request
 * gets as text, rather than a ClassCastException.
 */
class DecodedNumbersTest {
    private static final String REQUEST = """
            {"items": [{"id": "cube", "quantity": 8,
                        "dimensions": {"length": "100", "width": "100", "height": "100"}}],
             "containers": [{"id": "box",
                             "inner_dimensions": {"length": "200", "width": "200", "height": "200"}}]}""";

    private static Object packed() {
        return JsonReader.parse(JsonWriter.write(RequestPacker.pack(JsonReader.parse(REQUEST))));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> thawed(Object value) {
        return (Map<String, Object>) thaw(value);
    }

    private static Object thaw(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, element) -> copy.put((String) key, thaw(element)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            list.forEach(element -> copy.add(thaw(element)));
            return copy;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstItem(Map<String, Object> request) {
        return (Map<String, Object>) ((List<Object>) request.get("items")).get(0);
    }

    /** The issue list, or the refusal, as one comparable string. */
    private static String outcome(Supplier<List<ResultIssue>> validation) {
        try {
            return validation.get().toString();
        } catch (MalformedResult refusal) {
            return "refused: " + refusal.getMessage();
        }
    }

    private static String asText(String quantity) {
        String request = REQUEST.replace("\"quantity\": 8", "\"quantity\": " + quantity);
        return outcome(() -> ResultValidator.validate(request,
                JsonWriter.write(RequestPacker.pack(JsonReader.parse(REQUEST)))));
    }

    @Test
    void anIntegerAndAWholeDoubleMeasureAnswerAsTheirText() {
        Map<String, Object> request = thawed(JsonReader.parse(REQUEST));
        firstItem(request).put("quantity", 8);
        @SuppressWarnings("unchecked")
        Map<String, Object> dimensions = (Map<String, Object>) firstItem(request).get("dimensions");
        dimensions.put("length", 100.0);

        assertEquals(List.of(), ResultValidator.validate(request, packed()));
    }

    @Test
    void aDoubleQuantityGetsTheAnswerItsTextGets() {
        for (double quantity : new double[] {8.0, 8.5}) {
            assertEquals(asText(Double.toString(quantity)),
                    outcome(() -> ResultValidator.validate(withQuantity(quantity), packed())));
        }
    }

    @Test
    void aFloatIsReadAsItsOwnSpellingNotItsWidenedDouble() {
        assertEquals(asText("0.1"), outcome(() -> ResultValidator.validate(withQuantity(0.1f), packed())));
        assertEquals(new java.math.BigDecimal("0.1"), Json.decodedTree(0.1f));
    }

    @Test
    void aNonFiniteNumberOrANonJsonValueIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> ResultValidator.validate(withQuantity(Double.NaN), packed()));
        assertThrows(IllegalArgumentException.class,
                () -> ResultValidator.validate(withQuantity(new Object()), packed()));
    }

    private static Map<String, Object> withQuantity(Object quantity) {
        Map<String, Object> request = thawed(JsonReader.parse(REQUEST));
        firstItem(request).put("quantity", quantity);
        return request;
    }
}
