package com.packvium.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The validator gives the reference's verdict on every pair of the shared result-validation corpus:
 * the pairs that reach every issue code and refusal kind, each with the reference validator's
 * outcome, read from their JSON text. Agreement is the cross-language rule: the same issues (code
 * and detail, in order); a contract refusal with the same message, compared up to a quoted Python
 * exception; and any refusal where the reference fails on the documents another way.
 */
class ResultValidationCorpusTest {
    private static final Pattern QUOTES_PYTHON_ERROR = Pattern.compile(
            "^(placement is missing tick coordinates: |.*: lattice_summary is missing a canonical field: )");

    @Test
    void everyPairGetsTheReferenceVerdict() throws IOException {
        List<String> disagreements = new ArrayList<>();
        List<?> cases = corpus();
        for (int index = 0; index < cases.size(); index++) {
            Map<?, ?> testCase = (Map<?, ?>) cases.get(index);
            String reason = disagreement((Map<?, ?>) testCase.get("expected"),
                    outcome((String) testCase.get("request"), (String) testCase.get("result")));
            if (reason != null) {
                disagreements.add(index + ": " + reason);
            }
        }
        assertEquals(List.of(), disagreements);
        assertTrue(cases.size() >= 100, "the corpus quietly emptied itself");
    }

    @Test
    void theCorpusReachesEveryIssueCode() throws IOException {
        Set<String> raised = new TreeSet<>();
        for (Object entry : corpus()) {
            Object issues = ((Map<?, ?>) ((Map<?, ?>) entry).get("expected")).get("issues");
            if (issues != null) {
                ((List<?>) issues).forEach(issue -> raised.add((String) ((Map<?, ?>) issue).get("code")));
            }
        }
        assertEquals(86, raised.size(), raised.toString());
    }

    private static final String CUBE = "{\"length\": \"100\", \"width\": \"100\", \"height\": \"100\"}";
    private static final String TWO_CUBES = """
            {"configuration": {"time_limit_ms": 60000},
             "items": [{"id": "cube", "quantity": 2, "dimensions": %s, "weight": "1000 g"}],
             "containers": [{"id": "box", "inner_dimensions": %s, "tare_weight": "300 g"}]}""".formatted(CUBE, CUBE);
    private static final String COLD_ITEM = """
            {"configuration": {"time_limit_ms": 60000},
             "items": [{"id": "vaccine", "dimensions": %s, "tags": ["cold"]}],
             "containers": [{"id": "box", "inner_dimensions": %s}],
             "policy": {"as_of": 10, "rules": [{"id": "cold", "version": 1, "effective_at": 0, "priority": 1,
                        "require_container_tag": {"item_tag": "cold", "container_tag": "fridge"}}]}}"""
            .formatted(CUBE, CUBE);

    @Test
    void aReportedGrossWeightIsTheTarePlusThePayload() {
        assertEquals(List.of(), issuesWith(TWO_CUBES, result -> { }));
        assertEquals(List.of(), issuesWith(TWO_CUBES, result -> entry(result, "containers", 0).remove("gross_weight")));
        assertEquals(List.of("gross_weight_mismatch|box#1: reported 1, computed 10400000000"),
                issuesWith(TWO_CUBES, result -> entry(result, "containers", 0).put("gross_weight", Map.of("ticks", 1L))));
        assertEquals(List.of("gross_weight_mismatch|box#1: reported None, computed 10400000000"),
                issuesWith(TWO_CUBES, result -> entry(result, "containers", 0).put("gross_weight", Map.of())));
        for (Object wrongType : List.of("x", 1L, List.of())) {
            assertThrows(MalformedResult.class,
                    () -> issuesWith(TWO_CUBES, result -> entry(result, "containers", 0).put("gross_weight", wrongType)));
        }
    }

    @Test
    void twoContainersSharingAnIdAreReportedOncePerRepeat() {
        assertEquals(List.of("duplicate_container_id|box#1",
                        "placement_id_mismatch|cube#2 in box#1: reported [\"box#2\",0,0,0,\"cube\",\"LWH\"], "
                                + "expected [\"box#1\",0,0,0,\"cube\",\"LWH\"]"),
                issuesWith(TWO_CUBES, result -> entry(result, "containers", 1).put("id", "box#1")));
    }

    @Test
    void aContainerWithoutAnIdIsJudgedByItsPlacementIds() {
        assertEquals(List.of("placement_id_mismatch|cube#1 in : reported [\"box#1\",0,0,0,\"cube\",\"LWH\"], "
                        + "expected [\"\",0,0,0,\"cube\",\"LWH\"]"),
                issuesWith(TWO_CUBES, result -> entry(result, "containers", 0).remove("id")));
    }

    @Test
    void aPolicyCitationNamesTheWholeRuleAndVersion() {
        assertEquals(List.of(), issuesWith(COLD_ITEM, result -> { }));
        assertEquals(List.of(), issuesWith(COLD_ITEM, result -> cite(result, "cold@1")));
        for (String other : List.of("not-cold@1: x", "cold@12: x")) {
            assertEquals(List.of("invalid_proven_reason|vaccine#1: cites '" + other
                            + "', which names no rule that actually blocks it"),
                    issuesWith(COLD_ITEM, result -> cite(result, other)));
        }
    }

    /** An integer request field is judged by value, as every engine admits it. */
    @Test
    void aWholeFloatInTheRequestIsThatInteger() {
        Object request = JsonReader.parse(TWO_CUBES);
        Map<String, Object> result = RequestPacker.pack(request);
        String written = TWO_CUBES.replace("\"quantity\": 2", "\"quantity\": 2.0, \"stop_index\": 1.0, "
                        + "\"value\": 3.0, \"max_stacked_items\": 2.0")
                .replace("\"tare_weight\"", "\"quantity\": 5.0, \"max_items\": 1.0, \"cost_minor\": 0.0, \"tare_weight\"")
                .replace("\"time_limit_ms\"", "\"max_containers\": 2.0, \"time_limit_ms\"");
        assertEquals(ResultValidator.validate(JsonReader.parse(written.replace(".0", "")), result),
                ResultValidator.validate(JsonReader.parse(written), result));
        for (String wrong : List.of("2.5", "\"2\"", "true")) {
            Object refused = JsonReader.parse(TWO_CUBES.replace("\"quantity\": 2", "\"quantity\": " + wrong));
            MalformedResult error = assertThrows(MalformedResult.class,
                    () -> ResultValidator.validate(refused, result));
            assertEquals("items[0].quantity must be an integer", error.getMessage());
        }
    }

    private static void cite(Map<String, Object> result, String detail) {
        entry(result, "unpacked_items", 0).put("details", List.of(detail));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entry(Map<String, Object> result, String key, int index) {
        return (Map<String, Object>) ((List<Object>) result.get(key)).get(index);
    }

    /** This engine's answer to the request, edited, then judged: one {@code code|detail} per issue. */
    @SuppressWarnings("unchecked")
    private static List<String> issuesWith(String request, Consumer<Map<String, Object>> edit) {
        Object decoded = JsonReader.parse(request);
        Map<String, Object> result = (Map<String, Object>) thaw(RequestPacker.pack(decoded));
        edit.accept(result);
        return ResultValidator.validate(decoded, result).stream()
                .map(issue -> issue.code() + "|" + issue.detail()).toList();
    }

    private static Object thaw(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, element) -> copy.put(key, thaw(element)));
            return copy;
        }
        if (value instanceof List<?> list) {
            return new ArrayList<>(list.stream().map(ResultValidationCorpusTest::thaw).toList());
        }
        return value;
    }

    private static List<?> corpus() throws IOException {
        try (InputStream stream = Objects.requireNonNull(
                ResultValidationCorpusTest.class.getResourceAsStream("/result-validation/corpus.json"))) {
            Map<?, ?> document = (Map<?, ?>) JsonReader.parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals("packvium-result-validation-corpus/v1", document.get("format"));
            return (List<?>) document.get("cases");
        }
    }

    /** {@code {"issues": [{code, detail}...]}} or {@code {"refusal": {kind, message}}}. */
    private static Object outcome(String request, String result) {
        try {
            List<Map<String, Object>> issues = new ArrayList<>();
            for (ResultIssue issue : ResultValidator.validate(request, result)) {
                issues.add(Map.of("code", issue.code(), "detail", issue.detail()));
            }
            return issues;
        } catch (MalformedResult refusal) {
            return refusal;
        }
    }

    private static String disagreement(Map<?, ?> expected, Object actual) {
        if (expected.containsKey("issues")) {
            return expected.get("issues").equals(actual) ? null : "issues " + actual + ", reference " + expected;
        }
        Map<?, ?> reference = (Map<?, ?>) expected.get("refusal");
        if (!(actual instanceof MalformedResult refusal)) {
            return "answered " + actual + " where the reference refused " + reference;
        }
        if (!"contract".equals(reference.get("kind"))) {
            return null;
        }
        String message = (String) reference.get("message");
        Matcher quoted = QUOTES_PYTHON_ERROR.matcher(message);
        boolean same = refusal.kind() == MalformedResult.Kind.CONTRACT && (quoted.find()
                ? refusal.getMessage().startsWith(quoted.group(1)) : refusal.getMessage().equals(message));
        return same ? null : "refused " + refusal.kind() + " " + refusal.getMessage() + ", reference " + reference;
    }
}
