package com.isc.edrak.wire;

import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * What was asked, and what came back.
 *
 * <p>EdrakQi could say what a call <em>did</em> — an experience recalled, a
 * proposal made — and not what was said on either side of it. So a validator
 * watching the enterprise talk to EdrakQi saw decisions without the exchange
 * that produced them, and of 3,657 recorded calls by one agent the content of
 * every one was gone. This records the exchange itself.
 *
 * <p>Three properties it must have, and each is a decision rather than an
 * implementation detail:
 *
 * <p><strong>It must never change what it observes.</strong> A capture that can
 * fail a call is worse than no capture: it turns a reporting feature into an
 * availability risk on the enterprise's critical path. So every write is in its
 * own transaction, every failure is swallowed to a log line, and the caller is
 * never told. A missing row is a defect in the capture; a failed tool call
 * would be a defect in EdrakQi.
 *
 * <p><strong>It must never become a place to steal credentials from.</strong>
 * Any argument whose name suggests a secret is replaced before it is stored.
 * Tool arguments are not supposed to carry tokens and mostly do not, but a
 * capture is exactly where the exception would be preserved forever.
 *
 * <p><strong>It must say when it is showing part of something.</strong>
 * Payloads are capped, and the true byte length is recorded beside the capped
 * body with a flag. A reader can always tell a partial capture from a complete
 * one, which is the difference between truncation and misinformation.
 */
@Component
public class WireTap {

    private static final Logger log = LoggerFactory.getLogger(WireTap.class);

    /**
     * How much of each side to keep, by default: a mebibyte of characters.
     *
     * <p>It was sixteen thousand, and that cut a third of production's rows —
     * mostly {@code edrak.relationship_resume} answers, up to 215 KB — so the
     * wire held part of the conversation the owner asked to see whole (17
     * October 2026: "the whole conversation on all levels"). A mebibyte keeps
     * every answer production has given whole and still bounds a runaway: one
     * row can never be the 30.5 M characters EdrakQi once pushed into one
     * agent's sessions in three weeks. {@code edrak.wire.keep-chars}
     * ({@code EDRAK_WIRE_KEEP_CHARS}) moves it; whatever it is, a row past it
     * says so.
     */
    static final int KEEP_CHARS = 1_048_576;

    private static final String SECRET = "[redacted]";

    /** Argument names that must never be stored, matched case-insensitively. */
    private static final java.util.List<String> LOOKS_LIKE_A_SECRET = java.util.List.of(
            "token", "secret", "password", "passphrase", "authorization", "credential",
            "apikey", "api_key", "privatekey", "private_key", "bearer", "cookie", "session_secret",
            // An agent's identifier of a person (ADR-049 amendment 2, decisions 3 and 3a): only its keyed hash is kept.
            "handle", "userid");

    private final WireRecorder recorder;
    private final ObjectMapper json;
    private final Clock clock;
    private final boolean enabled;
    private final int keepChars;

    public WireTap(WireRecorder recorder, ObjectMapper json, Clock clock,
                   @Value("${edrak.wire.enabled:true}") boolean enabled,
                   @Value("${edrak.wire.keep-chars:" + KEEP_CHARS + "}") int keepChars) {
        this.recorder = recorder;
        this.json = json;
        this.clock = clock;
        this.enabled = enabled;
        // Below a kibibyte a capped request could not even say what it was; a
        // cap that small is a misconfiguration, not a choice.
        this.keepChars = Math.max(1_024, keepChars);
    }

    public boolean enabled() {
        return enabled;
    }

    /** The cap in force, so the reader can say how much of a row it is showing. */
    public int keepChars() {
        return keepChars;
    }

    public enum Direction { INBOUND, OUTBOUND }

    /**
     * Where an exchange was heard (V095). MCP is a tool call or notification
     * over the MCP transport; REST a request to the HTTP API; SSE a frame
     * EdrakQi pushed down a server-sent stream; HTTP an exchange EdrakQi
     * started with another agent over plain HTTP, such as Helix.
     */
    public enum Channel { MCP, REST, SSE, HTTP }

    public enum Outcome { ANSWERED, REFUSED, FAILED }

    /**
     * Records one exchange.
     *
     * <p>{@code REQUIRES_NEW} and a swallowed failure: see the class note. The
     * capture is subordinate to the thing it captures, always.
     */
    /**
     * Records one exchange, by handing it to {@link WireRecorder} and
     * returning. Redaction and capping happen here, on the caller's thread, so
     * that a credential never reaches the queue and the queue holds bounded
     * rows rather than whatever a fifty-object recall returned.
     */
    public void record(Direction direction, String toolName, CallerIdentity caller, String sessionPublicId,
                       String mcpSessionId, String endpointName, Map<String, Object> request,
                       String response, Outcome outcome, String errorText, long durationMs) {
        record(Channel.MCP, direction, toolName, caller, sessionPublicId, mcpSessionId, endpointName,
                request, response, outcome, errorText, durationMs, null);
    }

    /**
     * Records one exchange heard on {@code channel}. {@code toolName} names
     * what was exchanged: the tool, the route template of a REST call
     * ({@code POST /api/v1/agent-sessions/{id}/turns}), the event name of a
     * stream frame, or the remote operation of an HTTP exchange.
     * {@code statusCode} is the HTTP status for REST and HTTP, else null.
     */
    public void record(Channel channel, Direction direction, String toolName, CallerIdentity caller,
                       String sessionPublicId, String mcpSessionId, String endpointName,
                       Map<String, Object> request, String response, Outcome outcome, String errorText,
                       long durationMs, Integer statusCode) {
        record(channel, direction, toolName, caller, sessionPublicId, mcpSessionId, endpointName, request,
                response, outcome, errorText, durationMs, statusCode, null, null);
    }

    /**
     * Records one exchange whose bodies the caller already had to cut, with
     * the sizes they truly had.
     *
     * <p>A tap that tees a stream (a REST response, say) holds at most its own
     * buffer, so the text it hands over may already be part of what was said.
     * Measured here, that part would be recorded as the whole. {@code heardRequestBytes}
     * and {@code heardResponseBytes} are the sizes the tap saw go past, in
     * bytes, or null when unknown; when one is larger than what was handed
     * over, it is the size recorded and the row says it is part.
     */
    public void record(Channel channel, Direction direction, String toolName, CallerIdentity caller,
                       String sessionPublicId, String mcpSessionId, String endpointName,
                       Map<String, Object> request, String response, Outcome outcome, String errorText,
                       long durationMs, Integer statusCode, Long heardRequestBytes, Long heardResponseBytes) {
        if (!enabled) {
            return;
        }
        try {
            var requestText = asJson(withoutSecrets(request));
            // The true sizes of what was said, in UTF-8 bytes as the columns
            // are named, taken before anything is capped: a reader can always
            // set what is kept beside what there was.
            var requestBytes = utf8Bytes(requestText);
            var responseBytes = utf8Bytes(response);
            // Cut before it reached here: the tap's own count is the truth,
            // and what is kept is part of it.
            var cutBefore = false;
            if (heardRequestBytes != null && heardRequestBytes > requestBytes) {
                requestBytes = heardRequestBytes;
                cutBefore = true;
            }
            if (heardResponseBytes != null && heardResponseBytes > responseBytes) {
                responseBytes = heardResponseBytes;
                cutBefore = true;
            }
            // The answer side is redacted by the same names. A relationship
            // open answers with the session's resume token, and 271 of them
            // were kept in plain text before this (2026-10-16).
            response = withoutSecrets(response);
            // Judged on what is about to be capped, so the flag can never say
            // "whole" over a body that was cut.
            var truncated = cutBefore || longer(requestText) || longer(response);
            recorder.offer(new WireRow(UUID.randomUUID(), clock.instant(), channel.name(), direction.name(),
                    toolName == null ? "(unnamed)" : toolName,
                    caller == null ? null : caller.subject(),
                    caller == null || caller.actorType() == null ? null : caller.actorType().name(),
                    caller == null ? null : caller.agentId(),
                    sessionPublicId, mcpSessionId, CorrelationId.current(), endpointName,
                    outcome.name(), storable(cap(errorText)), durationMs,
                    capRequest(requestText), storable(cap(response)), requestBytes, responseBytes,
                    truncated, statusCode));
        } catch (RuntimeException notRecorded) {
            // Deliberately only a log line, and on this thread nothing but
            // building the row can fail. The exchange has already happened or
            // is about to be returned, and nothing about observing it may
            // interfere with it.
            log.warn("The wire was not recorded for {} {}: {}", direction, toolName, notRecorded.getMessage());
        }
    }

    private boolean longer(String text) {
        return text != null && text.length() > keepChars;
    }

    private String cap(String text) {
        if (!longer(text)) {
            return text;
        }
        // Never cut a character in half: a lone high surrogate is not text,
        // and the driver would write it as a question mark.
        var end = Character.isHighSurrogate(text.charAt(keepChars - 1)) ? keepChars - 1 : keepChars;
        return text.substring(0, end);
    }

    /** The key a request past the cap is kept under. */
    static final String TRUNCATED = "(truncated)";

    /**
     * The request as kept, always valid JSON.
     *
     * <p>The column is {@code jsonb} and the insert casts into it, so a capped
     * prefix of a JSON document — which is not JSON — failed the cast, and
     * because the writers insert in batches it took the other rows of its
     * batch down with it. A request past the cap is therefore kept as
     * {@code {"(truncated)": "<the prefix, as text>"}}: still readable, still
     * honest (the flag and the true size say it is part), and still jsonb.
     */
    private String capRequest(String requestText) {
        if (requestText == null) {
            return null;
        }
        if (!longer(requestText)) {
            return jsonbSafe(requestText);
        }
        try {
            return jsonbSafe(json.writeValueAsString(Map.of(TRUNCATED, cap(requestText))));
        } catch (RuntimeException notJson) {
            return "{\"" + TRUNCATED + "\":\"" + notJson.getClass().getSimpleName() + "\"}";
        }
    }

    /**
     * Postgres keeps no NUL in {@code text}, and {@code jsonb} refuses the
     * escape for one. Either in a single answer failed its whole batch, so a
     * NUL is kept as the replacement character: what was said still shows that
     * something unprintable was there.
     */
    private static String storable(String text) {
        return text == null || text.indexOf('\0') < 0 ? text : text.replace('\0', '�');
    }

    private static String jsonbSafe(String jsonText) {
        return storable(jsonText.replace("\\u0000", "\\uFFFD"));
    }

    /** UTF-8 length without encoding a copy: a mebibyte answer is not worth a second mebibyte to measure. */
    static long utf8Bytes(String text) {
        if (text == null) {
            return 0;
        }
        long bytes = 0;
        for (var i = 0; i < text.length(); i++) {
            var c = text.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    private String asJson(Map<String, Object> body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        try {
            return json.writeValueAsString(body);
        } catch (RuntimeException notJson) {
            return "{\"(unserialisable)\":\"" + notJson.getClass().getSimpleName() + "\"}";
        }
    }

    /** A copy with anything that looks like a credential replaced, at any depth. */
    static Map<String, Object> withoutSecrets(Map<String, Object> request) {
        if (request == null || request.isEmpty()) {
            return request;
        }
        var safe = new LinkedHashMap<String, Object>();
        request.forEach((name, value) -> safe.put(name, looksLikeASecret(name) ? SECRET : clean(value)));
        return safe;
    }

    /**
     * An answer as kept: JSON with every text or structure under a
     * secret-looking name replaced, at any depth. Numbers and flags are kept, so a count such as
     * {@code inputTokens} or a flag such as {@code sessionResumeTokenSupported}
     * stays readable. Text that is not JSON is kept as it is: it was never a
     * named field, and guessing at it would break what a reader needs.
     */
    static String withoutSecrets(String response) {
        if (response == null || response.isBlank()) {
            return response;
        }
        var trimmed = response.stripLeading();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return response;
        }
        try {
            var tree = READER.readTree(response);
            return redact(tree) ? READER.writeValueAsString(tree) : response;
        } catch (RuntimeException notJson) {
            return response;
        }
    }

    private static final ObjectMapper READER = new ObjectMapper();

    /** True when something was replaced. */
    private static boolean redact(tools.jackson.databind.JsonNode node) {
        var changed = false;
        if (node instanceof tools.jackson.databind.node.ObjectNode object) {
            for (var name : java.util.List.copyOf(object.propertyNames())) {
                var child = object.get(name);
                if (looksLikeASecret(name) && child != null && (child.isString() || child.isContainer())) {
                    object.put(name, SECRET);
                    changed = true;
                } else if (child != null && redact(child)) {
                    changed = true;
                }
            }
        } else if (node instanceof tools.jackson.databind.node.ArrayNode array) {
            for (var child : array) {
                changed |= redact(child);
            }
        }
        return changed;
    }

    @SuppressWarnings("unchecked")
    private static Object clean(Object value) {
        if (value instanceof Map<?, ?> map) {
            return withoutSecrets((Map<String, Object>) map);
        }
        if (value instanceof java.util.List<?> list) {
            return list.stream().map(WireTap::clean).toList();
        }
        return value;
    }

    private static boolean looksLikeASecret(String name) {
        if (name == null) {
            return false;
        }
        // Both separators come out of BOTH sides. Stripping them from the
        // patterns only let "api_key" through, which the test caught: the hole
        // in a redaction list is always the spelling nobody thought of, so the
        // comparison is made on a form that has no spellings left.
        var plain = plainly(name);
        return LOOKS_LIKE_A_SECRET.stream().anyMatch(s -> plain.contains(plainly(s)));
    }

    private static String plainly(String text) {
        return text.toLowerCase(java.util.Locale.ROOT).replace("-", "").replace("_", "").replace(".", "");
    }
}
