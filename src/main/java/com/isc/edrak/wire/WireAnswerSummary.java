package com.isc.edrak.wire;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What EdrakQi answered to one call, in a form a reader can say in a sentence.
 *
 * <p>The owner looked at the Agent conversations page on 19 October 2026 and
 * saw Labeeb's side and the person's, and not EdrakQi's. Every answer was on
 * the wire — 9,590 exchanges in seven days, each with its body — but a line
 * carried at most one note or message field, and otherwise the answer's field
 * names: "experiences, alreadyBegun, patterns, constraints". That reads as a
 * schema, not as something EdrakQi said.
 *
 * <p>So each answer becomes a summary: what EdrakQi did ({@code verb}: it
 * recalled, returned, accepted a proposal, decided, recorded, delivered
 * events, opened or closed), the object it named and the state it left, each
 * list it carried with how many and which, and the plain values beside them.
 * Structured, never a sentence — the console says it in the reader's
 * language, as it does every line. Nothing here is more than the stored body
 * already holds, and the stored body is already redacted ({@link WireTap}).
 */
final class WireAnswerSummary {

    /** What EdrakQi did in answering. */
    static final String RECALLED = "RECALLED";
    static final String RETURNED = "RETURNED";
    static final String ACCEPTED = "ACCEPTED";
    static final String DECIDED = "DECIDED";
    static final String RECORDED = "RECORDED";
    static final String DELIVERED = "DELIVERED";
    static final String OPENED = "OPENED";
    static final String CLOSED = "CLOSED";
    static final String NOTED = "NOTED";
    static final String ANSWERED = "ANSWERED";

    /** How many of each a summary names, so a line stays a line. */
    private static final int MOST_REFS = 8;
    private static final int MOST_PARTS = 6;
    private static final int MOST_FIELDS = 6;
    private static final int VALUE_CHARS = 120;

    /** A public id, as EdrakQi mints them: EXP-00000001, PAIN-00000012, SES-00000581. */
    static final Pattern PUBLIC_ID = Pattern.compile("^[A-Z][A-Z0-9]{1,11}-[0-9]{2,}$");
    private static final Pattern ID_IN_TEXT = Pattern.compile(
            "\"(?:canonicalPublicId|publicId|ref|pain)\"\\s*:\\s*\"([A-Z][A-Z0-9]{1,11}-[0-9]{2,})\"");

    /** Where an object's id is, in the order a reader would look. */
    private static final List<String> REF_KEYS = List.of("canonicalPublicId", "publicId", "ref", "pain", "assembly",
            "registryId", "code", "sessionId");
    /** Where an item is named when it has no id. */
    private static final List<String> NAME_KEYS = List.of("name", "title", "term", "label", "code", "statement", "text");

    /** Prose an answer carries; the line already says it as its text. */
    static final List<String> PROSE_KEYS = List.of("note", "message", "summary", "answer", "insistence", "reason",
            "guidance");

    /** Plumbing a reader does not need on the line; the body stays one click away. */
    private static final Set<String> PLUMBING = Set.of("correlationId", "queryId", "contentHash", "contextVersion",
            "resumeToken", "resyncBoundary", "replayed", "hash", "threshold");
    /** Objects that are a package of their own, not part of what was answered. */
    private static final Set<String> PACKAGES = Set.of("contextEnvelope", "sessionContext", "edrakqiIdentity",
            "answerabilityEvidence", "cursor", "validation", "attributes", "history",
            // A sync's answer carries EdrakQi's turn; it is said on its own line (EDRAKQI_TURN), not in the receipt's.
            "edrakqi");

    private WireAnswerSummary() {
    }

    /** What a tool is, for the verb: by its name, then by the dialogue's kind of call. */
    static String verbOf(String tool, String kind) {
        switch (kind == null ? "" : kind) {
            case "OPEN" -> {
                return OPENED;
            }
            case "CLOSE" -> {
                return CLOSED;
            }
            case "SYNC" -> {
                return RECORDED;
            }
            case "RESUME", "READ" -> {
                return DELIVERED;
            }
            case "ACK" -> {
                return NOTED;
            }
            default -> {
            }
        }
        var name = tool == null ? "" : tool.toLowerCase(Locale.ROOT);
        var dot = name.lastIndexOf('.');
        name = dot >= 0 ? name.substring(dot + 1) : name;
        if (name.startsWith("propose_")) {
            return ACCEPTED;
        }
        if (name.contains("recall") || name.startsWith("find_") || name.contains("search")) {
            return RECALLED;
        }
        if (name.startsWith("get_") || name.startsWith("trace_") || name.startsWith("console_ask")) {
            return RETURNED;
        }
        if (name.endsWith("_confirm") || name.endsWith("_reject") || name.endsWith("_defer")
                || name.startsWith("confirm_") || name.startsWith("reject_") || name.startsWith("negotiation_")
                || name.startsWith("contradiction_")) {
            return DECIDED;
        }
        if (name.startsWith("record_") || name.endsWith("_outcome") || name.startsWith("critique_")) {
            return RECORDED;
        }
        return ANSWERED;
    }

    /**
     * The summary of one answer, or null when nothing was answered.
     *
     * @param answer the body read as JSON (a map, a list, or text), or null when it could not be read
     * @param raw    the body as stored, for a body cut at the read limit
     */
    static Map<String, Object> of(String tool, String kind, Object answer, String raw) {
        var verb = verbOf(tool, kind);
        var out = new LinkedHashMap<String, Object>();
        out.put("verb", verb);
        if (answer instanceof Map<?, ?> m) {
            @SuppressWarnings("unchecked")
            var map = (Map<String, Object>) m;
            if (DELIVERED.equals(verb)) {
                delivered(map, out);
            } else {
                read(map, out);
            }
            return out;
        }
        if (answer instanceof List<?> list) {
            out.put("parts", List.of(part("items", list)));
            return out;
        }
        if (answer instanceof String text && !text.isBlank()) {
            // A tool that answers in prose: the line's text says it.
            return out;
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        // A body the reader could not read whole — cut at the read limit, or
        // at the capture's own cap: what ids it names still say what it was.
        out.put("cut", true);
        var refs = new ArrayList<String>();
        var found = ID_IN_TEXT.matcher(raw);
        while (found.find() && refs.size() < MOST_REFS) {
            if (!refs.contains(found.group(1))) {
                refs.add(found.group(1));
            }
        }
        if (!refs.isEmpty()) {
            out.put("parts", List.of(Map.of("what", "items", "n", refs.size(), "refs", refs)));
        }
        return out;
    }

    /** A resume's or an events read's answer: which events it handed over, by sequence and type. */
    private static void delivered(Map<String, Object> answer, Map<String, Object> out) {
        var refs = new ArrayList<String>();
        var types = new LinkedHashMap<String, Long>();
        var n = 0;
        for (var key : List.of("missedEvents", "events")) {
            if (answer.get(key) instanceof List<?> list) {
                for (var item : list) {
                    n++;
                    if (item instanceof Map<?, ?> e) {
                        var type = e.get("eventType") == null ? e.get("type") : e.get("eventType");
                        var label = type == null ? "EVENT" : String.valueOf(type);
                        types.merge(label, 1L, Long::sum);
                        if (refs.size() < MOST_REFS) {
                            var sequence = WireDialogue.number(e.get("sequence"));
                            refs.add((sequence == null ? "" : "#" + sequence + " ") + label);
                        }
                    }
                }
            }
        }
        out.put("parts", List.of(Map.of("what", "events", "n", n, "refs", refs)));
        if (!types.isEmpty()) {
            out.put("types", types);
        }
        if (Boolean.TRUE.equals(answer.get("contextChanged"))) {
            out.put("contextChanged", true);
        }
        if (answer.get("state") instanceof String state) {
            out.put("state", state);
        }
    }

    /** Any other answer: the object it named, the state it left, each list it carried, the plain values. */
    private static void read(Map<String, Object> answer, Map<String, Object> out) {
        var parts = new ArrayList<Map<String, Object>>();
        var fields = new LinkedHashMap<String, Object>();
        String ref = refOf(answer);
        String state = answer.get("state") instanceof String s ? s : null;
        String name = nameOf(answer);
        for (var e : answer.entrySet()) {
            var key = e.getKey();
            var v = e.getValue();
            if (PLUMBING.contains(key) || PACKAGES.contains(key) || PROSE_KEYS.contains(key)) {
                continue;
            }
            if (v instanceof List<?> list) {
                if (!list.isEmpty() && parts.size() < MOST_PARTS) {
                    parts.add(part(key, list));
                }
            } else if (v instanceof Map<?, ?> inner) {
                // One level down: a recall's lists sit in its "recall", an
                // experience's id in its "experience".
                @SuppressWarnings("unchecked")
                var nested = (Map<String, Object>) inner;
                if (ref == null) {
                    ref = refOf(nested);
                }
                if (state == null && nested.get("state") instanceof String s) {
                    state = s;
                }
                if (name == null) {
                    name = nameOf(nested);
                }
                for (var n : nested.entrySet()) {
                    if (PLUMBING.contains(n.getKey()) || PACKAGES.contains(n.getKey())) {
                        continue;
                    }
                    if (n.getValue() instanceof List<?> list && !list.isEmpty() && parts.size() < MOST_PARTS) {
                        parts.add(part(n.getKey(), list));
                    } else if (scalar(n.getValue()) && fields.size() < MOST_FIELDS && !REF_KEYS.contains(n.getKey())
                            && !"state".equals(n.getKey()) && !NAME_KEYS.contains(n.getKey())
                            && !PROSE_KEYS.contains(n.getKey()) && !fields.containsKey(n.getKey())) {
                        fields.put(n.getKey(), value(n.getValue()));
                    }
                }
            } else if (scalar(v) && fields.size() < MOST_FIELDS && !"state".equals(key)
                    && !(ref != null && ref.equals(v)) && !(name != null && name.equals(v))) {
                fields.put(key, value(v));
            }
        }
        if (ref != null) {
            out.put("ref", ref);
        }
        if (state != null) {
            out.put("state", state);
        }
        if (name != null && !name.equals(ref)) {
            out.put("name", WireDialogue.clip(name, VALUE_CHARS));
        }
        if (!parts.isEmpty()) {
            out.put("parts", parts);
        }
        if (!fields.isEmpty()) {
            out.put("fields", fields);
        }
    }

    /** One list an answer carried: its name, how many, and which (their ids, or their names). */
    private static Map<String, Object> part(String what, List<?> list) {
        var refs = new ArrayList<String>();
        for (var item : list) {
            if (refs.size() >= MOST_REFS) {
                break;
            }
            if (item instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked")
                var map = (Map<String, Object>) m;
                var id = refOf(map);
                var named = id != null ? id : nameOf(map);
                if (named != null) {
                    refs.add(WireDialogue.clip(named, 80));
                }
            } else if (scalar(item)) {
                refs.add(WireDialogue.clip(String.valueOf(item), 80));
            }
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("what", what);
        out.put("n", list.size());
        out.put("refs", refs);
        return out;
    }

    /** An object's public id: under a key a reader would look, or any value that is one. */
    static String refOf(Map<String, Object> m) {
        for (var key : REF_KEYS) {
            if (m.get(key) instanceof String s && PUBLIC_ID.matcher(s.strip()).matches()) {
                return s.strip();
            }
        }
        for (var v : m.values()) {
            if (v instanceof String s && PUBLIC_ID.matcher(s.strip()).matches()) {
                return s.strip();
            }
        }
        return null;
    }

    private static String nameOf(Map<String, Object> m) {
        for (var key : NAME_KEYS) {
            if (m.get(key) instanceof String s && !s.isBlank()) {
                return s.strip();
            }
        }
        return null;
    }

    private static boolean scalar(Object v) {
        return v instanceof String s ? !s.isBlank() : v instanceof Number || v instanceof Boolean;
    }

    private static Object value(Object v) {
        return v instanceof String s ? WireDialogue.clip(s, VALUE_CHARS) : v;
    }
}
