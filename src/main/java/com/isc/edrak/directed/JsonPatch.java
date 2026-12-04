package com.isc.edrak.directed;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RFC 6902 JSON Patch over the plain map-and-list tree the decomposition map
 * is held as: {@code add}, {@code remove}, {@code replace} and {@code test},
 * with RFC 6901 pointers. The map is changed only by applying patches, and the
 * patches applied are exactly the {@code map} events the agent receives, so an
 * agent that applies every event to the brief's map holds the same map EdrakQi
 * does (BAIP-001 §9.2, ADR-055).
 */
public final class JsonPatch {

    private JsonPatch() {
    }

    public static Map<String, Object> op(String op, String path, Object value) {
        var out = new LinkedHashMap<String, Object>();
        out.put("op", op);
        out.put("path", path);
        if (!"remove".equals(op)) {
            out.put("value", value);
        }
        return out;
    }

    public static Map<String, Object> add(String path, Object value) {
        return op("add", path, value);
    }

    public static Map<String, Object> replace(String path, Object value) {
        return op("replace", path, value);
    }

    /** A deep copy of a map-and-list tree. */
    @SuppressWarnings("unchecked")
    public static <T> T copy(T node) {
        if (node instanceof Map<?, ?> m) {
            var out = new LinkedHashMap<String, Object>();
            m.forEach((k, v) -> out.put(String.valueOf(k), copy(v)));
            return (T) out;
        }
        if (node instanceof List<?> l) {
            var out = new ArrayList<Object>(l.size());
            l.forEach(v -> out.add(copy(v)));
            return (T) out;
        }
        return node;
    }

    /** Applies every operation in order, mutating {@code document}. Throws on a path that does not resolve. */
    public static void apply(Map<String, Object> document, List<Map<String, Object>> operations) {
        for (var operation : operations) {
            applyOne(document, operation);
        }
    }

    @SuppressWarnings("unchecked")
    private static void applyOne(Map<String, Object> document, Map<String, Object> operation) {
        var op = String.valueOf(operation.get("op"));
        var tokens = tokens(String.valueOf(operation.get("path")));
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("A patch on the whole map is not allowed; name a member.");
        }
        Object parent = document;
        for (var i = 0; i < tokens.size() - 1; i++) {
            parent = child(parent, tokens.get(i));
        }
        var last = tokens.get(tokens.size() - 1);
        var value = operation.get("value");
        switch (op) {
            case "add" -> {
                if (parent instanceof Map<?, ?> m) {
                    ((Map<String, Object>) m).put(last, value);
                } else if (parent instanceof List<?> l) {
                    var list = (List<Object>) l;
                    if ("-".equals(last)) {
                        list.add(value);
                    } else {
                        list.add(index(last, list.size() + 1), value);
                    }
                } else {
                    throw new IllegalArgumentException("Cannot add under " + operation.get("path"));
                }
            }
            case "replace" -> {
                if (parent instanceof Map<?, ?> m) {
                    if (!m.containsKey(last)) {
                        throw new IllegalArgumentException("Nothing to replace at " + operation.get("path"));
                    }
                    ((Map<String, Object>) m).put(last, value);
                } else if (parent instanceof List<?> l) {
                    ((List<Object>) l).set(index(last, l.size()), value);
                } else {
                    throw new IllegalArgumentException("Cannot replace at " + operation.get("path"));
                }
            }
            case "remove" -> {
                if (parent instanceof Map<?, ?> m) {
                    if (m.remove(last) == null && !m.containsKey(last)) {
                        throw new IllegalArgumentException("Nothing to remove at " + operation.get("path"));
                    }
                } else if (parent instanceof List<?> l) {
                    l.remove(index(last, l.size()));
                } else {
                    throw new IllegalArgumentException("Cannot remove at " + operation.get("path"));
                }
            }
            case "test" -> {
                var actual = child(parent, last);
                if (actual == null ? value != null : !actual.equals(value)) {
                    throw new IllegalArgumentException("Test failed at " + operation.get("path"));
                }
            }
            default -> throw new IllegalArgumentException("Unsupported patch op '" + op + "'.");
        }
    }

    private static Object child(Object node, String token) {
        if (node instanceof Map<?, ?> m) {
            if (!m.containsKey(token)) {
                throw new IllegalArgumentException("No member '" + token + "'.");
            }
            return m.get(token);
        }
        if (node instanceof List<?> l) {
            return l.get(index(token, l.size()));
        }
        throw new IllegalArgumentException("Cannot descend into '" + token + "'.");
    }

    private static int index(String token, int bound) {
        try {
            var i = Integer.parseInt(token);
            if (i < 0 || i >= bound) {
                throw new IllegalArgumentException("Index " + token + " out of range.");
            }
            return i;
        } catch (NumberFormatException notIndex) {
            throw new IllegalArgumentException("'" + token + "' is not an array index.");
        }
    }

    private static List<String> tokens(String pointer) {
        if (pointer.isEmpty()) {
            return List.of();
        }
        if (!pointer.startsWith("/")) {
            throw new IllegalArgumentException("A JSON Pointer starts with '/': " + pointer);
        }
        var out = new ArrayList<String>();
        for (var raw : pointer.substring(1).split("/", -1)) {
            out.add(raw.replace("~1", "/").replace("~0", "~"));
        }
        return out;
    }
}
