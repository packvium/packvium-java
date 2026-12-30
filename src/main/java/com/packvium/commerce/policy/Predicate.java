package com.packvium.commerce.policy;

import java.util.Iterator;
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
     * Structural equality over JSON values, matching the other engines'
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
        if (left instanceof List<?> leftList && right instanceof List<?> rightList) {
            return equalLists(leftList, rightList);
        }
        if (left instanceof Map<?, ?> leftObject && right instanceof Map<?, ?> rightObject) {
            return equalObjects(leftObject, rightObject);
        }
        if (left instanceof Long leftNumber && right instanceof Long rightNumber) {
            return leftNumber.equals(rightNumber);
        }
        if (left instanceof String leftText && right instanceof String rightText) {
            return leftText.equals(rightText);
        }
        return left == null && right == null;
    }

    private static boolean equalLists(List<?> left, List<?> right) {
        if (left.size() != right.size()) {
            return false;
        }
        Iterator<?> others = right.iterator();
        for (Object entry : left) {
            if (!equalValues(entry, others.next())) {
                return false;
            }
        }
        return true;
    }

    /** The same keys with equal values; key order does not matter. O(n) per level. */
    private static boolean equalObjects(Map<?, ?> left, Map<?, ?> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (Map.Entry<?, ?> member : left.entrySet()) {
            if (!right.containsKey(member.getKey()) || !equalValues(member.getValue(), right.get(member.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /** Only reached with one Long and one Boolean. */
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
        if (haystack instanceof Map<?, ?> object) {
            // An object holds its keys: a string names one, and nothing else is a key.
            return needle instanceof String key && object.containsKey(key);
        }
        if (!(haystack instanceof List<?> list)) {
            throw new UnsupportedPredicateException("an in/not_in predicate needs a list, object or string value");
        }
        for (Object candidate : list) {
            if (equalValues(candidate, needle)) {
                return true;
            }
        }
        return false;
    }
}
