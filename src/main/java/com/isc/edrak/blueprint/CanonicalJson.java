package com.isc.edrak.blueprint;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A blueprint's content as one string, the same string for the same content wherever and whenever it is written, so
 * its SHA-256 can be recomputed by anyone holding the content (V149).
 *
 * <p>The rules: every object's keys in their natural (code point) order, at every depth; arrays in the order given,
 * since the order of a journey's steps is part of what it says, and the blueprint's builder sorts every array whose
 * order says nothing; numbers as integers where they are whole; no whitespace; text in UTF-8, escaped as JSON
 * escapes it. A value of a type JSON has no word for (an instant, a date) is written as its ISO text. What the
 * stored JSONB gives back reads to the same string again: PostgreSQL reorders keys and keeps values.
 */
public final class CanonicalJson {

    private static final ObjectMapper JSON = new ObjectMapper();

    private CanonicalJson() {
    }

    /** The canonical text of {@code value}. */
    public static String canonical(Object value) {
        return JSON.writeValueAsString(normalise(value));
    }

    /** The lower-case hex SHA-256 of the canonical text's UTF-8 bytes. */
    public static String sha256(Object value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical(value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Maps sorted by key, collections as lists, whole numbers as longs, everything else as JSON writes it. */
    static Object normalise(Object value) {
        if (value == null || value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Map<?, ?> map) {
            var sorted = new TreeMap<String, Object>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), normalise(v)));
            return sorted;
        }
        if (value instanceof Collection<?> list) {
            var out = new ArrayList<Object>(list.size());
            list.forEach(v -> out.add(normalise(v)));
            return out;
        }
        if (value instanceof Object[] array) {
            return normalise(List.of(array));
        }
        if (value instanceof Number n) {
            if (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte) {
                return n.longValue();
            }
            var d = new java.math.BigDecimal(n.toString());
            try {
                return d.longValueExact();
            } catch (ArithmeticException notWhole) {
                return d.stripTrailingZeros();
            }
        }
        if (value instanceof TemporalAccessor || value instanceof Enum<?> || value instanceof Character) {
            return value.toString();
        }
        if (value instanceof Record || !(value.getClass().getName().startsWith("java."))) {
            // A record or bean: as JSON reads it, then canonical.
            return normalise(JSON.convertValue(value, Object.class));
        }
        return value.toString();
    }
}
