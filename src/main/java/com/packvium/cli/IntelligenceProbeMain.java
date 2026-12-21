package com.packvium.cli;

import com.packvium.commerce.CommerceInputException;
import com.packvium.commerce.Document;
import com.packvium.commerce.catalog.CatalogRegistry;
import com.packvium.commerce.catalog.Snapshot;
import com.packvium.commerce.policy.Rule;
import com.packvium.outcomes.DuplicateEventMismatchError;
import com.packvium.outcomes.OutcomeError;
import com.packvium.outcomes.OutcomeEvent;
import com.packvium.outcomes.OutcomeEventNotFoundError;
import com.packvium.outcomes.OutcomeEventType;
import com.packvium.outcomes.OutcomeLedger;
import com.packvium.outcomes.UnsupportedOutcomeFieldError;
import com.packvium.pareto.CandidateResult;
import com.packvium.pareto.InconsistentAxesError;
import com.packvium.pareto.NonFiniteMetricError;
import com.packvium.pareto.Pareto;
import com.packvium.pareto.ParetoReportError;
import com.packvium.pareto.ProfileReport;
import com.packvium.recommendations.ApprovalRecord;
import com.packvium.recommendations.ExpectedDelta;
import com.packvium.recommendations.Recommendation;
import com.packvium.recommendations.RecommendationError;
import com.packvium.recommendations.Recommendations;
import com.packvium.serialization.JsonReader;
import com.packvium.simulation.MismatchedOrderCorpusError;
import com.packvium.simulation.OrderEvaluator;
import com.packvium.simulation.OrderRunResult;
import com.packvium.simulation.PolicyVersionPin;
import com.packvium.simulation.ScenarioError;
import com.packvium.simulation.ScenarioResult;
import com.packvium.simulation.ScenarioVersionPin;
import com.packvium.simulation.Simulation;
import com.packvium.support.CanonicalJson;
import com.packvium.support.PythonRepr;
import com.packvium.support.SortKey;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A test harness for cross-engine conformance; not a supported interface.
 *
 * <p>It answers intelligence-layer cases in batch, as {@code conformance/intelligence/README.md}
 * specifies: stdin is a JSON list of {@code {"operation", "arguments"}} cases, stdout one JSON line
 * per case, in order, each {@code {"answer": value}} or a refusal {@code {"error": code,
 * "message": text}}. A refusal is an answer, so the harness exits 0 unless it cannot run at all:
 * an error with no code in the table is rethrown, as the Python reference does.
 */
public final class IntelligenceProbeMain {
    private static final Set<String> TAGS = Set.of("int", "float", "str", "map");

    private IntelligenceProbeMain() {
    }

    public static void main(String[] arguments) throws IOException {
        PrintStream out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
        List<?> cases = (List<?>) JsonReader.parse(new String(System.in.readAllBytes(), StandardCharsets.UTF_8));
        for (Object entry : cases) {
            out.print(CanonicalJson.encode(outcome((Map<?, ?>) entry)));
            out.print('\n');
        }
        out.flush();
    }

    private static Map<String, Object> outcome(Map<?, ?> testCase) {
        Object arguments = decode(testCase.get("arguments"));
        try {
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("answer", operate((String) testCase.get("operation"), arguments));
            return answer;
        } catch (RuntimeException error) {
            return refusal(error);
        }
    }

    private static Object operate(String operation, Object arguments) {
        Map<?, ?> fields = asMap(arguments);
        return switch (operation) {
            case "dominates" -> Pareto.dominates(doubles(fields.get("a")), doubles(fields.get("b")),
                    booleans(fields.get("higher_is_better")));
            case "generate_report" -> generateReport(fields);
            case "ledger" -> ledger(fields);
            case "scenarios" -> scenarios(fields);
            case "approve_catalog" -> approveCatalog(fields);
            case "approve_policy" -> approvePolicy(fields);
            default -> throw new IllegalStateException("unknown operation " + operation);
        };
    }

    // ----------------------------------------------------------------- the typed encoding

    private static Object decode(Object value) {
        if (value instanceof List<?> list) {
            List<Object> decoded = new ArrayList<>(list.size());
            for (Object entry : list) {
                decoded.add(decode(entry));
            }
            return decoded;
        }
        if (!(value instanceof Map<?, ?> map)) {
            return value;
        }
        if (!isTag(map)) {
            return decodeRecord(map);
        }
        Map.Entry<?, ?> tag = map.entrySet().iterator().next();
        return decodeTag((String) tag.getKey(), tag.getValue());
    }

    private static boolean isTag(Map<?, ?> map) {
        return map.size() == 1 && TAGS.contains(map.keySet().iterator().next());
    }

    private static Map<String, Object> decodeRecord(Map<?, ?> map) {
        Map<String, Object> record = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            record.put((String) entry.getKey(), decode(entry.getValue()));
        }
        return record;
    }

    private static Object decodeTag(String tag, Object text) {
        return switch (tag) {
            case "int" -> integer((String) text);
            case "float" -> floating((String) text);
            case "str" -> text;
            case "map" -> decodePairs((List<?>) text);
            default -> throw new IllegalStateException("unknown value tag " + tag);
        };
    }

    private static Object integer(String text) {
        BigInteger value = new BigInteger(text);
        return value.bitLength() <= 63 ? (Object) value.longValue() : value;
    }

    private static double floating(String text) {
        return switch (text) {
            case "nan" -> Double.NaN;
            case "inf" -> Double.POSITIVE_INFINITY;
            case "-inf" -> Double.NEGATIVE_INFINITY;
            default -> Double.parseDouble(text);
        };
    }

    private static Map<String, Object> decodePairs(List<?> pairs) {
        Map<String, Object> decoded = new LinkedHashMap<>();
        for (Object pair : pairs) {
            List<?> entry = (List<?>) pair;
            decoded.put((String) entry.get(0), decode(entry.get(1)));
        }
        return decoded;
    }

    /** Python's {@code encode}: an integer or float tag, a {@code map} in code-point key order, a list. */
    private static Object encode(Object value) {
        if (value == null || value instanceof Boolean || value instanceof String) {
            return value;
        }
        if (value instanceof Long || value instanceof Integer || value instanceof BigInteger) {
            return tagged("int", value.toString());
        }
        if (value instanceof Double number) {
            return tagged("float", PythonRepr.floating(number));
        }
        if (value instanceof Map<?, ?> map) {
            return tagged("map", mapPairs(map));
        }
        if (value instanceof List<?> list) {
            List<Object> encoded = new ArrayList<>(list.size());
            for (Object entry : list) {
                encoded.add(encode(entry));
            }
            return encoded;
        }
        throw new IllegalArgumentException("cannot encode " + value.getClass().getName());
    }

    private static List<Object> mapPairs(Map<?, ?> map) {
        List<String> keys = new ArrayList<>();
        for (Object key : map.keySet()) {
            keys.add((String) key);
        }
        keys.sort(SortKey::compareCodePoints);
        List<Object> pairs = new ArrayList<>(keys.size());
        for (String key : keys) {
            List<Object> pair = new ArrayList<>(2);
            pair.add(key);
            pair.add(encode(map.get(key)));
            pairs.add(pair);
        }
        return pairs;
    }

    private static Map<String, Object> tagged(String tag, Object value) {
        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put(tag, value);
        return wrapped;
    }

    // ---------------------------------------------------------------------- argument readers

    private static Map<?, ?> asMap(Object value) {
        return (Map<?, ?>) value;
    }

    private static Map<String, Object> stringKeyed(Object value) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : asMap(value).entrySet()) {
            copy.put((String) entry.getKey(), entry.getValue());
        }
        return copy;
    }

    private static List<String> strings(Object value) {
        List<String> values = new ArrayList<>();
        for (Object entry : (List<?>) value) {
            values.add((String) entry);
        }
        return values;
    }

    private static long asLong(Object value) {
        if (value instanceof Long number) {
            return number;
        }
        throw new IllegalArgumentException("expected an integer within 64 bits: " + value);
    }

    private static Optional<Long> optionalLong(Object value) {
        return Optional.ofNullable(value).map(IntelligenceProbeMain::asLong);
    }

    private static Double toDouble(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalArgumentException("a metric must be a number");
    }

    /** A metric map: every value a double, a JSON null kept as a null. */
    private static Map<String, Double> doubles(Object value) {
        Map<String, Double> metrics = new LinkedHashMap<>();
        if (value == null) {
            return metrics;
        }
        for (Map.Entry<?, ?> entry : asMap(value).entrySet()) {
            metrics.put((String) entry.getKey(), toDouble(entry.getValue()));
        }
        return metrics;
    }

    private static Map<String, Boolean> booleans(Object value) {
        Map<String, Boolean> flags = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : asMap(value).entrySet()) {
            flags.put((String) entry.getKey(), (Boolean) entry.getValue());
        }
        return flags;
    }

    // ------------------------------------------------------------------- answer building

    private static Map<String, Object> reportAnswer(ProfileReport report) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("profile", report.profile());
        answer.put("pareto_optimal", report.paretoOptimal());
        answer.put("dominated", report.dominated());
        answer.put("winner", report.winner().orElse(null));
        return answer;
    }

    private static List<Object> reportAnswers(List<ProfileReport> reports) {
        List<Object> answers = new ArrayList<>(reports.size());
        for (ProfileReport report : reports) {
            answers.add(reportAnswer(report));
        }
        return answers;
    }

    // ------------------------------------------------------------------ pareto reports

    private static List<Object> generateReport(Map<?, ?> fields) {
        List<CandidateResult> candidates = new ArrayList<>();
        for (Object entry : (List<?>) fields.get("candidates")) {
            Map<?, ?> candidate = asMap(entry);
            candidates.add(new CandidateResult((String) candidate.get("profile"),
                    (String) candidate.get("engine"), doubles(candidate.get("metrics"))));
        }
        return reportAnswers(Pareto.generateReport(candidates, booleans(fields.get("higher_is_better"))));
    }

    // ------------------------------------------------------------------------- ledger

    private static List<Object> ledger(Map<?, ?> fields) {
        OutcomeLedger ledger = new OutcomeLedger();
        List<Object> answers = new ArrayList<>();
        for (Object step : (List<?>) fields.get("steps")) {
            answers.add(ledgerStep(ledger, asMap(step)));
        }
        return answers;
    }

    private static Map<String, Object> ledgerStep(OutcomeLedger ledger, Map<?, ?> step) {
        Map.Entry<?, ?> action = step.entrySet().iterator().next();
        try {
            return ledgerAction((String) action.getKey(), action.getValue(), ledger);
        } catch (OutcomeError | IllegalArgumentException error) {
            return refusal(error);
        }
    }

    private static Map<String, Object> ledgerAction(String action, Object argument, OutcomeLedger ledger) {
        if ("record".equals(action)) {
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("event", eventAnswer(ledger.record(event(asMap(argument)))));
            return answer;
        }
        List<String> eventIds = new ArrayList<>();
        for (OutcomeEvent event : ledgerQuery(action, argument, ledger)) {
            eventIds.add(event.eventId());
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("events", eventIds);
        return answer;
    }

    private static List<OutcomeEvent> ledgerQuery(String action, Object argument, OutcomeLedger ledger) {
        return switch (action) {
            case "events_for_decision" -> ledger.eventsForDecision((String) argument);
            case "current_view" -> ledger.currentView((String) argument);
            case "view_as_of" -> {
                List<?> pair = (List<?>) argument;
                yield ledger.viewAsOf((String) pair.get(0), asLong(pair.get(1)));
            }
            default -> throw new IllegalStateException("unknown ledger step " + action);
        };
    }

    private static OutcomeEvent event(Map<?, ?> fields) {
        String name = (String) fields.get("event_type");
        OutcomeEventType type = OutcomeEventType.tryFrom(name)
                .orElseThrow(() -> new IllegalArgumentException("unknown event type " + name));
        return new OutcomeEvent((String) fields.get("event_id"), (String) fields.get("decision_id"), type,
                stringKeyed(fields.get("payload")), asLong(fields.get("recorded_at")),
                Optional.ofNullable((String) fields.get("supersedes")));
    }

    private static Map<String, Object> eventAnswer(OutcomeEvent event) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("event_id", event.eventId());
        answer.put("decision_id", event.decisionId());
        answer.put("event_type", event.eventType().value());
        answer.put("payload", encode(event.payload()));
        answer.put("recorded_at", encode(event.recordedAt()));
        answer.put("supersedes", event.supersedes().orElse(null));
        return answer;
    }

    // --------------------------------------------------------------------- scenarios

    private static Map<String, Object> scenarios(Map<?, ?> fields) {
        ScenarioResult baseline = scenario(asMap(fields.get("baseline")));
        ScenarioResult treatment = scenario(asMap(fields.get("treatment")));
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("baseline", scenarioAnswer(baseline));
        answer.put("treatment", scenarioAnswer(treatment));
        if (fields.containsKey("higher_is_better")) {
            answer.put("comparison", reportAnswers(Simulation.compareScenarios(baseline, treatment,
                    booleans(fields.get("higher_is_better")))));
        }
        if (fields.containsKey("recommend")) {
            answer.put("recommendation", recommendationAnswer(
                    proposeFrom(asMap(fields.get("recommend")), baseline, treatment).orElse(null)));
        }
        return answer;
    }

    private static ScenarioResult scenario(Map<?, ?> fields) {
        return Simulation.runScenario((String) fields.get("scenario_id"), pin(fields.get("pin")),
                strings(fields.get("order_ids")), tableEvaluator((List<?>) fields.get("table")));
    }

    private static ScenarioVersionPin pin(Object raw) {
        Map<?, ?> fields = asMap(raw);
        return new ScenarioVersionPin(optionalLong(fields.get("catalog_version")),
                optionalLong(fields.get("tariff_version")), optionalLong(fields.get("policy_version")),
                policyVersions(fields.get("policy_versions")),
                Optional.ofNullable((String) fields.get("solver_version")));
    }

    private static List<PolicyVersionPin> policyVersions(Object value) {
        List<PolicyVersionPin> pins = new ArrayList<>();
        if (value == null) {
            return pins;
        }
        for (Object pair : (List<?>) value) {
            List<?> entry = (List<?>) pair;
            pins.add(new PolicyVersionPin((String) entry.get(0), asLong(entry.get(1))));
        }
        return pins;
    }

    /** The evaluator a fixture describes: each row answers one (order, version pin). */
    private static OrderEvaluator tableEvaluator(List<?> rows) {
        return (orderId, versionPin) -> {
            for (Object entry : rows) {
                Map<?, ?> row = asMap(entry);
                if (orderId.equals(row.get("order_id")) && pin(row.get("pin")).equals(versionPin)) {
                    return orderRun(row);
                }
            }
            throw new IllegalStateException("the table has no row for order " + orderId + " under this pin");
        };
    }

    private static OrderRunResult orderRun(Map<?, ?> row) {
        return new OrderRunResult((String) row.get("order_id"), (Boolean) row.get("succeeded"),
                doubles(row.get("metrics")), Optional.ofNullable((String) row.get("failure_reason")),
                Optional.empty());
    }

    private static Map<String, Object> scenarioAnswer(ScenarioResult result) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("scenario_id", result.scenarioId());
        answer.put("version_pin", pinAnswer(result.versionPin()));
        answer.put("order_ids", result.orderIds());
        answer.put("runs", runAnswers(result));
        answer.put("succeeded_count", encode((long) result.succeededCount()));
        answer.put("failed_count", encode((long) result.failedCount()));
        answer.put("confidence", encode(result.confidence()));
        return answer;
    }

    private static Map<String, Object> pinAnswer(ScenarioVersionPin pin) {
        List<Object> policyVersions = new ArrayList<>();
        for (PolicyVersionPin version : pin.policyVersions()) {
            policyVersions.add(List.of(version.ruleId(), encode(version.version())));
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("catalog_version", encode(pin.catalogVersion().orElse(null)));
        answer.put("tariff_version", encode(pin.tariffVersion().orElse(null)));
        answer.put("policy_version", encode(pin.policyVersion().orElse(null)));
        answer.put("policy_versions", policyVersions);
        answer.put("solver_version", pin.solverVersion().orElse(null));
        return answer;
    }

    private static List<Object> runAnswers(ScenarioResult result) {
        List<Object> runs = new ArrayList<>(result.runs().size());
        for (OrderRunResult run : result.runs()) {
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("order_id", run.orderId());
            answer.put("succeeded", run.succeeded());
            answer.put("metrics", encode(run.metrics()));
            answer.put("failure_reason", run.failureReason().orElse(null));
            runs.add(answer);
        }
        return runs;
    }

    // ----------------------------------------------------------------- recommendations

    private static Optional<Recommendation> proposeFrom(Map<?, ?> fields, ScenarioResult baseline,
            ScenarioResult treatment) {
        return Recommendations.propose((String) fields.get("recommendation_id"), (String) fields.get("proposal"),
                baseline, treatment, strings(fields.get("constraints")), (String) fields.get("rollback_plan"),
                Math.toIntExact(asLong(fields.get("minimum_cohort_size"))),
                toDouble(fields.get("minimum_confidence")));
    }

    private static Map<String, Object> recommendationAnswer(Recommendation recommendation) {
        if (recommendation == null) {
            return null;
        }
        List<Object> deltas = new ArrayList<>(recommendation.expectedDeltas().size());
        for (ExpectedDelta delta : recommendation.expectedDeltas()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("metric", delta.metric());
            entry.put("baseline_mean", encode(delta.baselineMean()));
            entry.put("treatment_mean", encode(delta.treatmentMean()));
            deltas.add(entry);
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("recommendation_id", recommendation.recommendationId());
        answer.put("proposal", recommendation.proposal());
        answer.put("supporting_order_ids", recommendation.supportingOrderIds());
        answer.put("expected_deltas", deltas);
        answer.put("confidence", encode(recommendation.confidence()));
        answer.put("constraints", recommendation.constraints());
        answer.put("rollback_plan", recommendation.rollbackPlan());
        return answer;
    }

    /** The recommendation an approval case approves: proposed from its own two scenarios. */
    private static Recommendation approvedRecommendation(Map<?, ?> fields) {
        ScenarioResult baseline = scenario(asMap(fields.get("baseline")));
        ScenarioResult treatment = scenario(asMap(fields.get("treatment")));
        return proposeFrom(asMap(fields.get("recommend")), baseline, treatment)
                .orElseThrow(() -> new IllegalStateException("an approval case must propose a recommendation"));
    }

    private static long nonNegativeApprovalTime(Object value) {
        long approvedAt = asLong(value);
        if (approvedAt < 0) {
            throw new IllegalArgumentException("approved_at cannot be negative");
        }
        return approvedAt;
    }

    private static Map<String, Object> approvalAnswer(ApprovalRecord record) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("recommendation_id", record.recommendationId());
        answer.put("approved_at", encode(record.approvedAt()));
        answer.put("published_version", encode(record.publishedVersion()));
        return answer;
    }

    // ------------------------------------------------------------------------ approvals

    /** The whole document is read, then the appended version as the one-version document holds it. */
    private static Map<String, Object> approveCatalog(Map<?, ?> fields) {
        Recommendation recommendation = approvedRecommendation(fields);
        long approvedAt = nonNegativeApprovalTime(fields.get("approved_at"));
        Document document = Document.load(stringKeyed(fields.get("document")));
        String catalogId = (String) fields.get("catalog_id");
        Map<String, Object> version = new LinkedHashMap<>();
        version.put("effective_at", fields.get("effective_at"));
        version.put("published_at", approvedAt);
        version.put("snapshot", fields.get("snapshot"));
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("catalog_id", catalogId);
        catalog.put("versions", List.of(version));
        Document appended = Document.load(Map.of("catalogs", List.of(catalog)));
        CatalogRegistry registry = document.catalogs().getOrDefault(catalogId, new CatalogRegistry(catalogId));
        Snapshot snapshot = appended.catalogs().get(catalogId).versions().get(0).snapshot();
        return approvalAnswer(Recommendations.approveCatalog(recommendation, registry, snapshot, approvedAt,
                asLong(fields.get("effective_at"))));
    }

    /** One policy rule version, read from the one-version document, approved into the document's policies. */
    private static Map<String, Object> approvePolicy(Map<?, ?> fields) {
        Recommendation recommendation = approvedRecommendation(fields);
        long approvedAt = nonNegativeApprovalTime(fields.get("approved_at"));
        Document document = Document.load(stringKeyed(fields.get("document")));
        String ruleId = (String) fields.get("rule_id");
        Map<String, Object> version = new LinkedHashMap<>();
        version.put("scope", fields.get("scope"));
        version.put("action", fields.get("action"));
        version.put("predicates", fields.get("predicates"));
        version.put("priority", fields.get("priority"));
        version.put("effective_at", fields.get("effective_at"));
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("rule_id", ruleId);
        rule.put("versions", List.of(version));
        Rule appended = Document.load(Map.of("policy_rules", List.of(rule))).policies().versions(ruleId).get(0);
        return approvalAnswer(Recommendations.approvePolicy(recommendation, document.policies(), ruleId,
                appended.scope(), appended.action(), appended.predicates(), appended.priority(), approvedAt,
                asLong(fields.get("effective_at"))));
    }

    // ----------------------------------------------------------------------- refusals

    private static Map<String, Object> refusal(RuntimeException error) {
        Map<String, Object> refusal = new LinkedHashMap<>();
        refusal.put("error", errorCode(error));
        refusal.put("message", error.getMessage());
        return refusal;
    }

    /** The class of each error, most specific first, as the Python reference matches them. */
    private static String errorCode(RuntimeException error) {
        if (error instanceof NonFiniteMetricError) {
            return "non_finite_metric";
        }
        if (error instanceof InconsistentAxesError) {
            return "inconsistent_axes";
        }
        if (error instanceof ParetoReportError) {
            return "pareto_report";
        }
        if (error instanceof DuplicateEventMismatchError) {
            return "duplicate_event_mismatch";
        }
        if (error instanceof OutcomeEventNotFoundError) {
            return "outcome_event_not_found";
        }
        if (error instanceof UnsupportedOutcomeFieldError) {
            return "unsupported_outcome_field";
        }
        if (error instanceof OutcomeError) {
            return "outcome";
        }
        if (error instanceof MismatchedOrderCorpusError) {
            return "mismatched_order_corpus";
        }
        if (error instanceof ScenarioError) {
            return "scenario";
        }
        if (error instanceof RecommendationError) {
            return "recommendation";
        }
        if (error instanceof CommerceInputException) {
            return "commerce_input";
        }
        if (error instanceof IllegalArgumentException) {
            return "invalid_argument";
        }
        throw error;
    }
}
