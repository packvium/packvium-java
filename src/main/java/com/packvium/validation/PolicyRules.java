package com.packvium.validation;

import com.packvium.support.SortKey;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The participating policy rules, resolved from the request alone (docs/POLICY-RULES.md). A second
 * implementation of the engines' resolution, so a bug they share cannot hide behind agreement.
 */
final class PolicyRules {
    private static final String CONTAINER_TAG_FORM = "require_container_tag";
    private static final Comparator<Object> CITATION_ORDER = (left, right) -> {
        int byPriority = whole(right, "priority").compareTo(whole(left, "priority"));
        return byPriority != 0 ? byPriority : SortKey.compareCodePoints(text(left), text(right));
    };

    private PolicyRules() {
    }

    /**
     * The rules in force at {@code as_of} that apply to the shipment, the latest version of each id
     * kept, in citation order: priority descending, then id by code point. A rule an engine would
     * refuse is skipped; a policy without a readable {@code as_of} or shipment participates none.
     */
    static List<Object> resolve(Object request) {
        Object policy = Json.get(request, "policy");
        if (!Json.isDict(policy) || !(Json.get(policy, "rules") instanceof List<?> declared)
                || declared.isEmpty()) {
            return List.of();
        }
        BigInteger asOf = Json.strictInt(Json.get(policy, "as_of"));
        Object shipment = Json.get(policy, "shipment");
        if (asOf == null || asOf.signum() < 0 || !PolicyRuleForms.isReadableShipment(shipment)) {
            return List.of();
        }
        Map<String, Object> latest = new HashMap<>();
        for (Object rule : declared) {
            if (participates(rule, asOf, shipment)) {
                keepLatest(latest, rule);
            }
        }
        List<Object> ordered = new ArrayList<>(latest.values());
        ordered.sort(CITATION_ORDER);
        return List.copyOf(ordered);
    }

    /** The rules that name a {@code require_container_tag} form, in the same citation order. */
    static List<Object> containerTagSubset(List<Object> rules) {
        return rules.stream().filter(rule -> Json.has(rule, CONTAINER_TAG_FORM)).toList();
    }

    private static boolean participates(Object rule, BigInteger asOf, Object shipment) {
        return PolicyRuleForms.isReadable(rule)
                && whole(rule, "effective_at").compareTo(asOf) <= 0
                && appliesToShipment(rule, shipment);
    }

    private static void keepLatest(Map<String, Object> latest, Object rule) {
        String id = text(rule);
        Object current = latest.get(id);
        if (current == null || supersedes(rule, current)) {
            latest.put(id, rule);
        }
    }

    /** Whether {@code candidate} outranks {@code current} on (effective_at, version). */
    private static boolean supersedes(Object candidate, Object current) {
        int byEffect = whole(candidate, "effective_at").compareTo(whole(current, "effective_at"));
        return byEffect != 0 ? byEffect > 0 : whole(candidate, "version").compareTo(whole(current, "version")) > 0;
    }

    /** Every fact the rule's {@code applies_to} names equals the shipment's; absent scope applies to all. */
    private static boolean appliesToShipment(Object rule, Object shipment) {
        if (!(Json.get(rule, "applies_to") instanceof Map<?, ?> scope)) {
            return true;
        }
        Map<?, ?> facts = shipment instanceof Map<?, ?> known ? known : Map.of();
        return scope.entrySet().stream()
                .allMatch(fact -> Json.equals(facts.get(fact.getKey()), fact.getValue()));
    }

    /** A readable rule's integer field, which the reader has already checked is present. */
    private static BigInteger whole(Object rule, String key) {
        return Json.strictInt(Json.get(rule, key));
    }

    private static String text(Object rule) {
        return Json.text(Json.get(rule, "id"), "id");
    }
}
