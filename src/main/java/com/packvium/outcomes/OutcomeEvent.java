package com.packvium.outcomes;

import com.packvium.support.JsonValue;
import com.packvium.support.PythonRepr;
import com.packvium.support.SortKey;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One immutable fact about one decision: which alternative was chosen, the carton really used, a
 * measurement, a repack, damage, a return or an operator override.
 *
 * <p>Never changed once recorded. A correction is a <em>new</em> event whose {@code supersedes}
 * names this one's id, so the history of what was believed is kept.
 *
 * @param eventId this event's own id, which makes a duplicate delivery idempotent
 * @param decisionId the decision it is about, typically the job's idempotency key in the caller's system
 * @param eventType what kind of fact it records
 * @param payload the fact itself, restricted to {@link OutcomeEventType#allowedFields()}
 * @param recordedAt when it was recorded, in the caller's epoch milliseconds
 * @param supersedes the id of an earlier event this one corrects
 */
public record OutcomeEvent(String eventId, String decisionId, OutcomeEventType eventType,
        Map<String, Object> payload, long recordedAt, Optional<String> supersedes) {
    /** Refuses missing ids, a negative time, a self-correction and any field outside the vocabulary. */
    public OutcomeEvent {
        Objects.requireNonNull(eventType, "eventType");
        if (eventId == null || eventId.isEmpty()) {
            throw new IllegalArgumentException("event_id is required");
        }
        if (decisionId == null || decisionId.isEmpty()) {
            throw new IllegalArgumentException("decision_id is required");
        }
        if (recordedAt < 0) {
            throw new IllegalArgumentException("recorded_at cannot be negative");
        }
        if (supersedes.isPresent() && supersedes.get().equals(eventId)) {
            throw new IllegalArgumentException("an event cannot supersede itself");
        }
        validatePayload(eventType, payload);
        refuseNan(payload);
        payload = admitted(payload);
    }

    /**
     * A null-tolerant copy -- a payload value may be absent, as the reference's None may be --
     * with every integral number within plus or minus 2^53 - 1 read as the integer it is, so
     * {@code 5} and {@code 5.0} are one value and {@code -0.0} is {@code 0} (D-6). A
     * number past that range is kept as it was given, an integer as a {@code Long} or
     * {@code BigInteger} and a floating-point number as a {@code Double}, and two numbers are one
     * value when their exact values are equal ({@link #sameContent}): nothing is rounded, clamped or
     * refused for its size (the owner's decision of 2026-12-19). Nested lists and maps
     * are copied too: the caller keeps the ones it passed, and changing them must not rewrite a
     * recorded event. O(payload).
     */
    private static Map<String, Object> admitted(Map<String, Object> payload) {
        Map<String, Object> admitted = new LinkedHashMap<>();
        payload.forEach((name, value) -> admitted.put(name, admittedValue(value)));
        return Collections.unmodifiableMap(admitted);
    }

    private static Object admittedValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((name, entry) -> copy.put(name, admittedValue(entry)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(entry -> copy.add(admittedValue(entry)));
            return Collections.unmodifiableList(copy);
        }
        return JsonValue.integer(value).<Object>map(whole -> whole).orElseGet(() -> exact(value));
    }

    /** A NaN equals nothing, itself included, so no redelivery of the event could ever match. */
    private static void refuseNan(Map<String, Object> payload) {
        payload.keySet().stream().sorted(SortKey::compareCodePoints).forEach(name -> {
            if (holdsNan(payload.get(name))) {
                throw new IllegalArgumentException("payload field " + PythonRepr.string(name) + " is not a number");
            }
        });
    }

    private static boolean holdsNan(Object value) {
        if (value instanceof Double || value instanceof Float) {
            return Double.isNaN(((Number) value).doubleValue());
        }
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().anyMatch(OutcomeEvent::holdsNan);
        }
        return value instanceof List<?> list && list.stream().anyMatch(OutcomeEvent::holdsNan);
    }

    /**
     * Identical content, as the ledger judges a duplicate delivery: every field equal, the payload by
     * value, where two numbers are equal when their exact mathematical values are, so the integer
     * {@code 2^60} is the double {@code 2.0^60} and {@code Long.MAX_VALUE} is not {@code 2.0^63}
     *. The record's own {@code equals} stays as it was. O(size of the payloads).
     */
    boolean sameContent(OutcomeEvent event) {
        return eventId.equals(event.eventId)
                && decisionId.equals(event.decisionId) && eventType == event.eventType
                && recordedAt == event.recordedAt && supersedes.equals(event.supersedes)
                && sameValue(payload, event.payload);
    }

    private static boolean sameValue(Object left, Object right) {
        if (left instanceof Number a && right instanceof Number b) {
            return sameNumber(a, b);
        }
        if (left instanceof Map<?, ?> a && right instanceof Map<?, ?> b) {
            return a.size() == b.size() && a.entrySet().stream()
                    .allMatch(entry -> b.containsKey(entry.getKey()) && sameValue(entry.getValue(), b.get(entry.getKey())));
        }
        if (left instanceof List<?> a && right instanceof List<?> b) {
            if (a.size() != b.size()) {
                return false;
            }
            for (int index = 0; index < a.size(); index++) {
                if (!sameValue(a.get(index), b.get(index))) {
                    return false;
                }
            }
            return true;
        }
        return Objects.equals(left, right);
    }

    private static boolean sameNumber(Number left, Number right) {
        BigDecimal a = exactValue(left);
        BigDecimal b = exactValue(right);
        if (a == null || b == null) {
            return a == b && Double.valueOf(left.doubleValue()).equals(right.doubleValue());
        }
        return a.compareTo(b) == 0;
    }

    /** The exact value of a number, or null for a NaN or an infinity. */
    private static BigDecimal exactValue(Number number) {
        if (number instanceof BigInteger big) {
            return new BigDecimal(big);
        }
        if (number instanceof Long || number instanceof Integer) {
            return BigDecimal.valueOf(number.longValue());
        }
        double value = number.doubleValue();
        return Double.isNaN(value) || Double.isInfinite(value) ? null : new BigDecimal(value);
    }

    private static boolean isExactInteger(Object value) {
        return value instanceof Long || value instanceof Integer || value instanceof BigInteger;
    }

    /** An exact integer in its one spelling, a {@code Long} where it fits, so equal values are equal objects. */
    private static Object exact(Object value) {
        if (value instanceof Integer small) {
            return small.longValue();
        }
        if (value instanceof BigInteger big && big.bitLength() <= 63) {
            return big.longValue();
        }
        return value;
    }

    /** An original event, correcting nothing. */
    public OutcomeEvent(String eventId, String decisionId, OutcomeEventType eventType, Map<String, Object> payload,
            long recordedAt) {
        this(eventId, decisionId, eventType, payload, recordedAt, Optional.empty());
    }

    private static void validatePayload(OutcomeEventType eventType, Map<String, Object> payload) {
        List<String> unsupported = new ArrayList<>();
        for (String field : payload.keySet()) {
            if (!eventType.allowedFields().contains(field)) {
                unsupported.add(field);
            }
        }
        if (unsupported.isEmpty()) {
            return;
        }
        unsupported.sort(SortKey::compareCodePoints);
        List<String> allowed = new ArrayList<>(eventType.allowedFields());
        allowed.sort(SortKey::compareCodePoints);
        throw new UnsupportedOutcomeFieldError("event type " + PythonRepr.string(eventType.value())
                + " does not support field(s) " + PythonRepr.strings(unsupported)
                + "; allowed: " + PythonRepr.strings(allowed));
    }
}
