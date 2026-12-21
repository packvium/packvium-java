package com.packvium.serialization;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The built-in conversion the Python engine's request reader applies to a raw configuration value:
 * the iteration {@code tuple(value)} performs, with Python's own refusal text, so a request the
 * rules let through is read, or refused, as the Python engine reads it. The seed's {@code int(value)}
 * left in 1.14.0: admission now holds it to an exact integer (D-5).
 */
final class PythonCoercion {
    private PythonCoercion() {
    }

    /** What {@code for x in value} yields: list items, object keys, or a string's characters. */
    static List<Object> iterated(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        if (value instanceof Map<?, ?> object) {
            return new ArrayList<>(object.keySet());
        }
        if (value instanceof String text) {
            List<Object> characters = new ArrayList<>();
            text.codePoints().forEach(point -> characters.add(new String(Character.toChars(point))));
            return characters;
        }
        throw new IllegalArgumentException("'" + typeName(value) + "' object is not iterable");
    }

    static String typeName(Object value) {
        if (value == null) {
            return "NoneType";
        }
        if (value instanceof Boolean) {
            return "bool";
        }
        if (value instanceof Long || value instanceof BigInteger) {
            return "int";
        }
        if (value instanceof BigDecimal || value instanceof Double) {
            return "float";
        }
        if (value instanceof String) {
            return "str";
        }
        return value instanceof List ? "list" : "dict";
    }
}
