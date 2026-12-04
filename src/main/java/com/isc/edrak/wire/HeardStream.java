package com.isc.edrak.wire;

import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One stream EdrakQi pushes to an agent, heard frame by frame (ADR-073).
 *
 * <p>The wire heard what an agent asked over MCP and what it was told, and not
 * a word of what EdrakQi said unprompted: the session events on the SSE
 * fallback, a directed session's directives, the {@code notifications/edrak/*}
 * pushed down the agent's MCP listening stream. For a directed session that is
 * most of the conversation, because EdrakQi drives every turn of it. This
 * hears it: one OUTBOUND row per frame with the data exactly as it was written,
 * one when the stream opens and one when it closes and why.
 *
 * <p>Three choices, each deliberate:
 *
 * <p><strong>A frame is recorded after it is written, never before or
 * instead.</strong> The sink writes, then tells this what happened. Recording
 * is an enqueue (see {@link WireRecorder}) and every failure is swallowed, so a
 * stream is neither slowed nor broken by being heard.
 *
 * <p><strong>A failed write is recorded once.</strong> The delivery actor
 * retries a pending event every five seconds while no channel takes it; an MCP
 * session with no listening stream would otherwise put a FAILED row on the
 * wire every five seconds for as long as the agent is away. The first failure
 * of a frame is the fact; its retries are not news.
 *
 * <p><strong>Keep-alives are counted, not recorded.</strong> A stream open for
 * an hour sends two hundred and forty of them and says nothing in any. Their
 * count is on the close row, which is where a reader asking "was the stream
 * alive" looks.
 *
 * <p>Only an agent's stream is heard. A person reading a conversation from the
 * console (SessionWatch, the traffic and activity streams, the wire's own live
 * view) is an observer of the conversation, not a party to it, and a stream
 * opened with a person's credential is left alone — {@link #of} answers the
 * silent stream for it.
 */
public final class HeardStream {

    /** The tool name of the row that says a stream opened. */
    public static final String OPENED = "stream.open";
    /** The tool name of the row that says a stream closed, and why. */
    public static final String CLOSED = "stream.close";

    private static final HeardStream UNHEARD = new HeardStream(null, null, null, null, null, null);

    private final WireTap tap;
    private final WireTap.Channel channel;
    private final String route;
    private final CallerIdentity caller;
    private final String sessionPublicId;
    private final String mcpSessionId;
    private final long openedAt = System.nanoTime();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong frames = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong heartbeats = new AtomicLong();
    private final AtomicLong fragments = new AtomicLong();
    /** The frame whose failure is already on the wire; its retries are not recorded again. */
    private volatile String lastFailed;

    private HeardStream(WireTap tap, WireTap.Channel channel, String route, CallerIdentity caller,
                        String sessionPublicId, String mcpSessionId) {
        this.tap = tap;
        this.channel = channel;
        this.route = route;
        this.caller = caller;
        this.sessionPublicId = sessionPublicId;
        this.mcpSessionId = mcpSessionId;
    }

    /**
     * The stream {@code caller} holds on {@code sessionPublicId}, heard on
     * {@code channel}. {@code route} names it: the REST route an SSE stream
     * was opened on, or the MCP method notifications go out under. Silent when
     * the wire is off or absent, or when the caller is a person.
     */
    public static HeardStream of(WireTap tap, WireTap.Channel channel, String route, CallerIdentity caller,
                                 String sessionPublicId, String mcpSessionId) {
        if (tap == null || !tap.enabled() || caller == null || caller.actorType() == ActorType.HUMAN) {
            return UNHEARD;
        }
        return new HeardStream(tap, channel, route, caller, sessionPublicId, mcpSessionId);
    }

    /** A stream nobody hears: for sinks built without the wire, and for a person's stream. */
    public static HeardStream unheard() {
        return UNHEARD;
    }

    public boolean heard() {
        return tap != null;
    }

    /**
     * Records the opening, with whatever says where the stream resumed from,
     * and hears the emitter's end: completion, timeout or error, whichever
     * comes first, is the close.
     */
    public HeardStream opened(SseEmitter emitter, Map<String, Object> detail) {
        if (!heard()) {
            return this;
        }
        try {
            var request = new LinkedHashMap<String, Object>();
            request.put("route", route);
            if (detail != null) {
                request.putAll(detail);
            }
            tap.record(channel, WireTap.Direction.OUTBOUND, OPENED, caller, sessionPublicId, mcpSessionId, route,
                    request, null, WireTap.Outcome.ANSWERED, null, 0L, null);
            if (emitter != null) {
                emitter.onTimeout(() -> closed("TIMEOUT", null));
                emitter.onError(e -> closed("ERROR", e == null ? null : e.getMessage()));
                emitter.onCompletion(() -> closed("COMPLETED", null));
            }
        } catch (RuntimeException notHeard) {
            // Subordinate, like every capture: the stream opens regardless.
        }
        return this;
    }

    /**
     * One frame, written. {@code kind} is the row's tool name: the event's
     * kind, which is the SSE event name on the directed stream and the event
     * type where the name is the same for every frame. {@code data} is exactly
     * what went down the stream.
     */
    public void sent(String kind, String event, long id, String eventType, String data, boolean replay,
                     long durationMs) {
        if (!heard() || closed.get()) {
            return;
        }
        frames.incrementAndGet();
        record(kind, event, id, eventType, data, replay, WireTap.Outcome.ANSWERED, null, durationMs);
    }

    /** One frame that could not be written: the client is gone, or the transport refused it. Recorded once. */
    public void failed(String kind, String event, long id, String eventType, String data, boolean replay,
                       Throwable cause, long durationMs) {
        refused(kind, event, id, eventType, data, replay,
                cause == null ? null : cause.getClass().getSimpleName() + ": " + cause.getMessage(), durationMs);
    }

    /**
     * One frame not written, for a reason said in plain words — the MCP session
     * is gone, no listening stream is open — rather than an exception's.
     * Recorded once, as {@link #failed} is.
     */
    public void refused(String kind, String event, long id, String eventType, String data, boolean replay,
                        String reason, long durationMs) {
        if (!heard() || closed.get()) {
            return;
        }
        var key = event + "#" + id;
        if (key.equals(lastFailed)) {
            return;
        }
        lastFailed = key;
        failures.incrementAndGet();
        record(kind, event, id, eventType, data, replay, WireTap.Outcome.FAILED,
                reason == null ? "not written" : reason, durationMs);
    }

    /** A keep-alive went out. Counted for the close row, never recorded alone. */
    public void heartbeat() {
        if (heard()) {
            heartbeats.incrementAndGet();
        }
    }

    /**
     * A piece of a frame that is sent whole afterwards — a model's streamed
     * text, before the assembled text frame. Counted for the close row; the
     * whole is the frame that is recorded.
     */
    public void fragment() {
        if (heard()) {
            fragments.incrementAndGet();
        }
    }

    /** The stream ended, for {@code reason}. Only the first end is recorded. */
    public void closed(String reason, String detail) {
        if (!heard() || !closed.compareAndSet(false, true)) {
            return;
        }
        try {
            var request = new LinkedHashMap<String, Object>();
            request.put("route", route);
            request.put("reason", reason);
            if (detail != null) {
                request.put("detail", detail);
            }
            request.put("frames", frames.get());
            request.put("failedFrames", failures.get());
            request.put("heartbeats", heartbeats.get());
            if (fragments.get() > 0) {
                request.put("fragments", fragments.get());
            }
            tap.record(channel, WireTap.Direction.OUTBOUND, CLOSED, caller, sessionPublicId, mcpSessionId, route,
                    request, null, WireTap.Outcome.ANSWERED, null, (System.nanoTime() - openedAt) / 1_000_000L, null);
        } catch (RuntimeException notHeard) {
            // Subordinate: the stream is closing anyway.
        }
    }

    private void record(String kind, String event, long id, String eventType, String data, boolean replay,
                        WireTap.Outcome outcome, String error, long durationMs) {
        try {
            var request = new LinkedHashMap<String, Object>();
            request.put("route", route);
            request.put("event", event);
            request.put("id", id);
            request.put("eventType", eventType);
            if (replay) {
                request.put("replay", true);
            }
            tap.record(channel, WireTap.Direction.OUTBOUND, kind, caller, sessionPublicId, mcpSessionId, route,
                    request, data, outcome, error, durationMs, null);
        } catch (RuntimeException notHeard) {
            // Subordinate: the frame has already gone, or failed on its own.
        }
    }
}
