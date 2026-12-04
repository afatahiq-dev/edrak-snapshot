package com.isc.edrak.session.delivery;

import com.isc.edrak.wire.HeardStream;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * The fallback channel of §12: a session-bound SSE stream
 * ({@code GET /api/v1/sessions/{id}/stream}). Same envelope, event name
 * {@value #EVENT}; a comment line as the keep-alive.
 *
 * <p>Every frame is heard on the wire after it is written (ADR-073), with the
 * data exactly as sent; keep-alives are only counted. A sink built without a
 * {@link HeardStream} is heard by nobody.
 */
public final class SseSink implements DeliverySink {

    public static final String CHANNEL = "SESSION_SSE";
    public static final String EVENT = "edrak_event";

    private final SseEmitter emitter;
    private final ObjectMapper json;
    private final HeardStream heard;
    private volatile boolean open = true;

    public SseSink(SseEmitter emitter, ObjectMapper json) {
        this(emitter, json, HeardStream.unheard());
    }

    public SseSink(SseEmitter emitter, ObjectMapper json, HeardStream heard) {
        this.emitter = emitter;
        this.json = json;
        this.heard = heard == null ? HeardStream.unheard() : heard;
        emitter.onCompletion(() -> open = false);
        emitter.onTimeout(() -> open = false);
        emitter.onError(e -> open = false);
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public boolean send(EdrakEvent event) {
        if (!open) {
            return false;
        }
        String data = null;
        var began = System.nanoTime();
        try {
            data = json.writeValueAsString(event);
            emitter.send(SseEmitter.event().id(String.valueOf(event.sequence())).name(EVENT).data(data));
            // The event name is the same for every frame here, so the row is named for the event's kind.
            heard.sent(event.eventType(), EVENT, event.sequence(), event.eventType(), data, false, since(began));
            return true;
        } catch (IOException | RuntimeException gone) {
            open = false;
            heard.failed(event.eventType(), EVENT, event.sequence(), event.eventType(), data, false, gone, since(began));
            heard.closed("CLIENT_GONE", gone.getMessage());
            return false;
        }
    }

    @Override
    public boolean heartbeat() {
        if (!open) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().comment("keep-alive"));
            heard.heartbeat();
            return true;
        } catch (IOException | RuntimeException gone) {
            open = false;
            heard.closed("CLIENT_GONE", gone.getMessage());
            return false;
        }
    }

    /** Milliseconds since {@code began}, a {@link System#nanoTime()} reading. */
    public static long since(long began) {
        return (System.nanoTime() - began) / 1_000_000L;
    }
}
