package com.packvium.commerce.policy;

import com.packvium.support.PhpArrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One condition over the caller-supplied context: context[field] &lt;op&gt; value (or, for
 * EXISTS/ABSENT, just whether field is present).
 *
 * <p>Values are the JSON values {@link com.packvium.serialization.JsonReader} yields. The
 * commerce document and request hold every number in a value or context to an exact integer
 * first ({@code Shape.exactValue}), so {@code 2.0} arrives here as 2. A
 * number that is still not a {@code Long} -- only a direct caller can pass one -- never equals
 * anything.
 */
public record Predicate(PolicyScope scope, String field, PolicyOperator operator, Optional<Object> value) {
    public Predicate {
        if (field.isEmpty()) {
            throw new IllegalArgumentException("field is required");
        }
        boolean unary = operator == PolicyOperator.EXISTS || operator == PolicyOperator.ABSENT;
        if (!unary && value.isEmpty()) {
            throw new IllegalArgumentException("operator '" + operator.value() + "' requires a value");
        }
    }

    public Predicate(PolicyScope scope, String field, PolicyOperator operator) {
        this(scope, field, operator, Optional.empty());
    }

    public boolean matches(Map<String, ?> context) {
        if (operator == PolicyOperator.EXISTS) {
            return context.containsKey(field);
        }
        if (operator == PolicyOperator.ABSENT) {
            return !context.containsKey(field);
        }
        if (!context.containsKey(field)) {
            return false;
        }
        Object actual = context.get(field);
        Object expected = value.orElse(null);
        return switch (operator) {
            case EQUALS -> equalValues(actual, expected);
            case NOT_EQUALS -> !equalValues(actual, expected);
            case IN -> contains(expected, actual);
            case NOT_IN -> !contains(expected, actual);
            default -> throw new UnsupportedPredicateException(
                    "unsupported policy operator '" + operator.value() + "'");
        };
    }

    /**
     * Structural equality over JSON values, matching the PHP engine's
     * semantics exactly -- including that a boolean equals the integer it stands for,
     * which is the one place a naive equality would disagree and quietly change a decision.
     */
    private static boolean equalValues(Object left, Object right) {
        if (left instanceof Boolean || right instanceof Boolean) {
            if (left instanceof Boolean leftFlag && right instanceof Boolean rightFlag) {
                return leftFlag.equals(rightFlag);
            }
            return (left instanceof Long || right instanceof Long) && asInteger(left) == asInteger(right);
        }
        if (PhpArrays.isArray(left) && PhpArrays.isArray(right)) {
            return equalArrays(left, right);
        }
        if (left instanceof Long leftNumber && right instanceof Long rightNumber) {
            return leftNumber.equals(rightNumber);
        }
        if (left instanceof String leftText && right instanceof String rightText) {
            return leftText.equals(rightText);
        }
        return left == null && right == null;
    }

    /**
     * Two lists, or two objects, of the same size with equal values under each key; an object's
     * key order does not matter. O(n) per level, plus one hash map of the right side's keys.
     */
    private static boolean equalArrays(Object left, Object right) {
        if (PhpArrays.count(left) != PhpArrays.count(right) || PhpArrays.isList(left) != PhpArrays.isList(right)) {
            return false;
        }
        Map<Object, Object> rightByKey = byKey(right);
        List<Object> keys = PhpArrays.keys(left);
        List<Object> values = PhpArrays.values(left);
        for (int index = 0; index < keys.size(); index++) {
            Object key = keys.get(index);
            if (!rightByKey.containsKey(key) || !equalValues(values.get(index), rightByKey.get(key))) {
                return false;
            }
        }
        return true;
    }

    /** The array's values under its keys as PHP holds them. O(n). */
    private static Map<Object, Object> byKey(Object array) {
        Map<Object, Object> entries = new HashMap<>();
        List<Object> keys = PhpArrays.keys(array);
        List<Object> values = PhpArrays.values(array);
        for (int index = 0; index < keys.size(); index++) {
            entries.put(keys.get(index), values.get(index));
        }
        return entries;
    }

    /** A string key as PHP stores it: an integer when it spells one. */
    private static Object phpKey(String key) {
        return PhpArrays.isIntegerKey(key) ? (Object) Long.parseLong(key) : key;
    }

    /** Only reached with one Long and one Boolean, as PHP's (int) cast is there. */
    private static long asInteger(Object value) {
        if (value instanceof Boolean flag) {
            return flag ? 1 : 0;
        }
        return (Long) value;
    }

    private static boolean contains(Object haystack, Object needle) {
        if (haystack instanceof String text) {
            return needle instanceof String fragment && (fragment.isEmpty() || text.contains(fragment));
        }
        if (!PhpArrays.isArray(haystack)) {
            throw new UnsupportedPredicateException("an in/not_in predicate needs a list, object or string value");
        }
        if (!PhpArrays.isList(haystack)) {
            // An object holds its keys: a string names one, and nothing else is a key.
            return needle instanceof String key && PhpArrays.keys(haystack).contains(phpKey(key));
        }
        for (Object candidate : PhpArrays.values(haystack)) {
            if (equalValues(candidate, needle)) {
                return true;
            }
        }
        return false;
    }
}
