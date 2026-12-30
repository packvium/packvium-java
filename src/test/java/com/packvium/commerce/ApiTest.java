package com.packvium.commerce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.packvium.serialization.JsonReader;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Canonical outputs and messages were taken from the reference engine. */
class ApiTest {
    private static final String TARIFFS = "{\"tariffs\":[{\"carrier_id\":\"acme\",\"service_id\":\"ground\","
            + "\"versions\":[{\"effective_at\":0,\"dimensional_weight_divisor\":5000,"
            + "\"cost_per_dimensional_kg_minor\":{\"zone-a\":450}}]}]}";

    @SuppressWarnings("unchecked") // JsonReader yields an object for a JSON object literal
    private static Map<String, Object> json(String text) {
        return (Map<String, Object>) JsonReader.parse(text);
    }

    @Test
    void quotesTheDocumentedExample() {
        Map<String, Object> result = Commerce.quote(json(TARIFFS), json("{\"carrier_id\":\"acme\","
                + "\"service_id\":\"ground\",\"tariff_version\":1,\"zone\":\"zone-a\",\"actual_weight_g\":2000,"
                + "\"volume_mm3\":1000000}"));
        assertEquals("{\"api_version\":1,\"quote\":{\"accessorial_charges_minor\":[],\"actual_weight_g\":2000,"
                + "\"base_charge_minor\":900,\"billed_weight_g\":2000,\"carrier_id\":\"acme\","
                + "\"dimensional_weight_g\":200,\"fuel_surcharge_minor\":0,\"minimum_charge_applied\":false,"
                + "\"service_id\":\"ground\",\"tariff_version\":1,\"total_minor\":900,\"zone\":\"zone-a\"},"
                + "\"status\":\"ok\"}", Commerce.canonicalJson(result));
    }

    @Test
    void rejectsAnUnpriceableZoneWithStructuredFields() {
        Map<String, Object> result = Commerce.quote(json(TARIFFS), json("{\"carrier_id\":\"acme\","
                + "\"service_id\":\"ground\",\"as_of\":5,\"zone\":\"a\\u2028b\\b\",\"actual_weight_g\":1,"
                + "\"volume_mm3\":1}"));
        assertEquals("{\"api_version\":1,\"error\":{\"code\":\"unavailable_zone\",\"fields\":{\"carrier_id\":\"acme\","
                + "\"service_id\":\"ground\",\"tariff_version\":1,\"zone\":\"a\u2028b\\b\"}},\"status\":\"rejected\"}",
                Commerce.canonicalJson(result));
    }

    @Test
    void reportsUnknownKeysInCodePointOrder() {
        CommerceInputException error = assertThrows(CommerceInputException.class,
                () -> Commerce.quote(json(TARIFFS), json("{\"carrier_id\":\"acme\",\"service_id\":\"ground\","
                        + "\"tariff_version\":1,\"zone\":\"z\",\"actual_weight_g\":1,\"volume_mm3\":1,"
                        + "\"\\ud83d\\ude00\":1,\"z\":2,\"A\":3}")));
        assertEquals("request: unrecognised key(s) ['A', 'z', '😀']", error.getMessage());
    }

    @Test
    void refusesABooleanWhereAnIntegerBelongs() {
        CommerceInputException error = assertThrows(CommerceInputException.class,
                () -> Commerce.quote(json(TARIFFS), json("{\"carrier_id\":\"acme\",\"service_id\":\"ground\","
                        + "\"tariff_version\":1,\"zone\":\"z\",\"actual_weight_g\":true,\"volume_mm3\":1}")));
        assertEquals("request.actual_weight_g: expected an exact integer", error.getMessage());
    }

    /** Past 2^53 - 1 JavaScript has already rounded the number, so every engine refuses it. */
    @Test
    void holdsIntegersToTheSafeCeiling() {
        String request = "{\"carrier_id\":\"acme\",\"service_id\":\"ground\",\"tariff_version\":1,"
                + "\"zone\":\"zone-a\",\"actual_weight_g\":%s,\"volume_mm3\":1}";
        for (String outside : List.of("9007199254740992", "-9007199254740992", "100000000000000000000")) {
            CommerceInputException error = assertThrows(CommerceInputException.class,
                    () -> Commerce.quote(json(TARIFFS), json(request.formatted(outside))));
            assertEquals("request.actual_weight_g: expected an exact integer", error.getMessage());
        }
        CommerceInputException zone = assertThrows(CommerceInputException.class,
                () -> Commerce.quote(json(TARIFFS.replace("450", "9007199254740992")),
                        json(request.formatted("1"))));
        assertEquals("document.tariffs[0].versions[0].cost_per_dimensional_kg_minor['zone-a']: expected an exact "
                + "integer", zone.getMessage());
    }

    /** A whole number written as a float is that integer (A13-02); a fraction is still refused. Python's answers. */
    @Test
    void readsAWholeFloatAsTheInteger() {
        Map<String, Object> result = Commerce.quote(json(TARIFFS), json("{\"carrier_id\":\"acme\","
                + "\"service_id\":\"ground\",\"tariff_version\":1.0,\"zone\":\"zone-a\",\"actual_weight_g\":2000.0,"
                + "\"volume_mm3\":1000000}"));
        assertEquals(Commerce.canonicalJson(Commerce.quote(json(TARIFFS), json("{\"carrier_id\":\"acme\","
                + "\"service_id\":\"ground\",\"tariff_version\":1,\"zone\":\"zone-a\",\"actual_weight_g\":2000,"
                + "\"volume_mm3\":1000000}"))), Commerce.canonicalJson(result));
        String request = "{\"carrier_id\":\"acme\",\"service_id\":\"ground\",\"tariff_version\":1,"
                + "\"zone\":\"zone-a\",\"actual_weight_g\":%s,\"volume_mm3\":1}";
        for (String refused : List.of("2000.5", "9007199254740992.0")) {
            CommerceInputException error = assertThrows(CommerceInputException.class,
                    () -> Commerce.quote(json(TARIFFS), json(request.formatted(refused))));
            assertEquals("request.actual_weight_g: expected an exact integer", error.getMessage());
        }
    }

    private static String rule(String operator, String value) {
        return "{\"policy_rules\":[{\"rule_id\":\"r\",\"versions\":[{\"scope\":\"hazmat\",\"action\":\"reject\","
                + "\"priority\":1,\"effective_at\":0,\"predicates\":[{\"scope\":\"hazmat\",\"field\":\"f\","
                + "\"operator\":\"" + operator + "\",\"value\":" + value + "}]}]}]}";
    }

    private static Map<String, Object> decide(String operator, String value, String context) {
        return Commerce.evaluatePolicy(json(rule(operator, value)),
                json("{\"scope\":\"hazmat\",\"as_of\":0,\"context\":" + context + "}"));
    }

    /** {@code 2.0} and {@code 2} are one value on either side of a predicate, top-level or in a list. */
    @Test
    void aWholeFloatEqualsTheIntegerInAPolicy() {
        String rejected = "{\"api_version\":1,\"decision\":{\"allowed\":false,\"citation\":{\"action\":\"reject\","
                + "\"priority\":1,\"reason\":\"\",\"rule_id\":\"r\",\"version\":1},\"scope\":\"hazmat\"},"
                + "\"status\":\"ok\"}";
        assertEquals(rejected, Commerce.canonicalJson(decide("equals", "2.0", "{\"f\":2}")));
        assertEquals(rejected, Commerce.canonicalJson(decide("equals", "2", "{\"f\":2.0}")));
        assertEquals(rejected, Commerce.canonicalJson(decide("in", "[1, 2.0]", "{\"f\":2}")));
    }

    /** The first refusal is at the same path in every engine: keys in code-point order, quoted with repr(). */
    @Test
    void refusesAFractionInsideAPolicyValueOrContextAtItsPath() {
        CommerceInputException value = assertThrows(CommerceInputException.class,
                () -> decide("equals", "{\"b\":1.5,\"a\":[true,2.5]}", "{\"f\":1}"));
        assertEquals("document.policy_rules[0].versions[0].predicates[0].value['a'][1]: expected an exact integer",
                value.getMessage());
        CommerceInputException nested = assertThrows(CommerceInputException.class,
                () -> decide("equals", "1", "{\"z\":1.5,\"b\":{\"y\":true,\"x\":\"s\",\"w\":[null,0.5]}}"));
        assertEquals("request.context['b']['w'][1]: expected an exact integer", nested.getMessage());
        CommerceInputException quoted = assertThrows(CommerceInputException.class,
                () -> decide("equals", "1", "{\"it's\":0.5}"));
        assertEquals("request.context[\"it's\"]: expected an exact integer", quoted.getMessage());
    }

    /** An answer would let {@code not_in 5} allow everything; a rule nobody reaches changes nothing. */
    @Test
    void membershipInAValueThatHoldsNothingIsRefusedOnceReached() {
        for (String operator : List.of("in", "not_in")) {
            for (String value : List.of("5", "true")) {
                CommerceInputException error = assertThrows(CommerceInputException.class,
                        () -> decide(operator, value, "{\"f\":1}"));
                assertEquals("document.policy_rules: an in/not_in predicate needs a list, object or string value",
                        error.getMessage());
                assertEquals("ok", decide(operator, value, "{}").get("status"));
            }
        }
    }

    /**: keys that spell 0..n-1 do not make an object a list. */
    @Test
    void readsAnObjectKeyedByConsecutiveIntegersAsAnObject() {
        assertEquals("ok", decide("equals", "1", "{\"0\":1}").get("status"));
        String allowed = "{\"api_version\":1,\"decision\":{\"allowed\":true,\"citation\":null,"
                + "\"scope\":\"hazmat\"},\"status\":\"ok\"}";
        assertEquals(allowed, Commerce.canonicalJson(decide("equals", "{\"0\":1}", "{\"f\":[1]}")));
        assertEquals(allowed, Commerce.canonicalJson(decide("equals", "{}", "{\"f\":[]}")));
        assertEquals(allowed, Commerce.canonicalJson(decide("in", "{\"0\":7}", "{\"f\":7}")));
    }

    @Test
    void tellsAnEmptyObjectFromAnEmptyList() {
        CommerceInputException list = assertThrows(CommerceInputException.class,
                () -> Commerce.evaluatePolicy(json("{\"policy_rules\":{}}"),
                        json("{\"scope\":\"customer\",\"as_of\":0,\"context\":{}}")));
        assertEquals("document.policy_rules: expected a list", list.getMessage());
        CommerceInputException object = assertThrows(CommerceInputException.class,
                () -> Commerce.evaluatePolicy(json("{}"),
                        json("{\"scope\":\"customer\",\"as_of\":0,\"context\":[]}")));
        assertEquals("request.context: expected an object", object.getMessage());
    }

    @Test
    void rejectsAnUnknownCatalog() {
        Map<String, Object> result = Commerce.catalogVersionInfo(json("{}"),
                json("{\"catalog_id\":\"c\",\"resolved_at\":0,\"version\":2}"));
        assertEquals("{\"api_version\":1,\"error\":{\"code\":\"catalog_not_found\",\"fields\":{\"catalog_id\":\"c\"}},"
                + "\"status\":\"rejected\"}", Commerce.canonicalJson(result));
    }

    @Test
    void refusesANegativeResolutionTime() {
        CommerceInputException error = assertThrows(CommerceInputException.class,
                () -> Commerce.catalogVersionInfo(json("{}"), json("{\"catalog_id\":\"c\",\"resolved_at\":-1}")));
        assertEquals("request.resolved_at: cannot be negative", error.getMessage());
    }

    @Test
    void encodesAnEmptyObjectAsAnObject() {
        assertEquals("{\"a\":{},\"b\":[1]}", Commerce.canonicalJson(Map.of("b", List.of(1L), "a", Map.of())));
    }
}
