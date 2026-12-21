package com.packvium.validation;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Whether an engine would admit a policy rule as written (docs/POLICY-RULES.md). The validator
 * judges a result, so a rule an engine would refuse is skipped, not reported. Kept here rather
 * than read from an engine, so a bug the engine shares cannot hide behind agreement with it.
 */
final class PolicyRuleForms {
    private static final String MAX_KEY = "max";
    private static final Set<String> SHIPMENT_FACTS = Set.of("facility", "customer", "carrier", "service");
    private static final Map<String, List<String>> FORMS = Map.of(
            "separate_tags", List.of("tag", "from_tag"),
            "require_container_tag", List.of("item_tag", "container_tag"),
            "limit_tag_per_container", List.of("tag", MAX_KEY));

    private PolicyRuleForms() {
    }

    /** A rule has exactly one form key, and that form's object holds exactly the form's keys. */
    static boolean isReadable(Object rule) {
        if (!Json.isDict(rule)) {
            return false;
        }
        String form = formName(rule);
        return form != null
                && nonEmptyText(Json.get(rule, "id"))
                && atLeast(Json.get(rule, "version"), 1)
                && atLeast(Json.get(rule, "effective_at"), 0)
                && atLeast(Json.get(rule, "priority"), 0)
                && isReadableShipment(Json.get(rule, "applies_to"))
                && isReadableForm(form, Json.get(rule, form));
    }

    /** An absent or null shipment, or an object of shipment facts holding non-empty text. */
    static boolean isReadableShipment(Object raw) {
        if (raw == null) {
            return true;
        }
        if (!(raw instanceof Map<?, ?> facts)) {
            return false;
        }
        return SHIPMENT_FACTS.containsAll(facts.keySet())
                && facts.values().stream().allMatch(PolicyRuleForms::nonEmptyText);
    }

    private static String formName(Object rule) {
        List<String> named = FORMS.keySet().stream().filter(name -> Json.has(rule, name)).toList();
        return named.size() == 1 ? named.get(0) : null;
    }

    private static boolean isReadableForm(String name, Object raw) {
        if (!(raw instanceof Map<?, ?> form) || !form.keySet().equals(Set.copyOf(FORMS.get(name)))) {
            return false;
        }
        return FORMS.get(name).stream().allMatch(key -> MAX_KEY.equals(key)
                ? atLeast(form.get(key), 0)
                : nonEmptyText(form.get(key)));
    }

    /** Python's {@code isinstance(value, int) and not isinstance(value, bool) and value >= minimum}. */
    private static boolean atLeast(Object value, long minimum) {
        BigInteger whole = Json.strictInt(value);
        return whole != null && whole.compareTo(BigInteger.valueOf(minimum)) >= 0;
    }

    private static boolean nonEmptyText(Object value) {
        return value instanceof String text && !text.isEmpty();
    }
}
