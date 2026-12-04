package com.isc.edrak.session.delivery;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * A human reading a conversation as it happens, over SSE.
 *
 * <p>Shaped like {@link SseSink} and deliberately not the same thing. The
 * session's actor holds an event pending until a channel takes it, and
 * {@link #counts()} is false here so that a validator opening a console
 * cannot settle an event the agent never received. On 4 October 2026 the
 * obvious implementation of console watching was to point the browser at
 * {@code GET /api/v1/sessions/{id}/stream}; that endpoint both attaches a
 * counting sink and calls {@code acknowledgedForReplay}, so watching would
 * have cleared the agent's pending backlog and marked as delivered whatever
 * the watcher happened to be looking at. This type exists so observation
 * cannot do that.
 *
 * <p>The frame name differs from the agent channel's for the same reason the
 * class does: what a watcher receives is a copy of somebody else's post, and
 * calling it by the same name invites code that treats the two as
 * interchangeable.
 */
public final class ObserverSink implements DeliverySink {

    public static final String CHANNEL = "CONSOLE_WATCH";
    public static final String EVENT = "edrak_event_observed";

    private final SseEmitter emitter;
    private final ObjectMapper json;
    private volatile boolean open = true;

    public ObserverSink(SseEmitter emitter, ObjectMapper json) {
        this.emitter = emitter;
        this.json = json;
        emitter.onCompletion(() -> open = false);
        emitter.onTimeout(() -> open = false);
        emitter.onError(e -> open = false);
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    /** Never. Watching is not delivering. */
    @Override
    public boolean counts() {
        return false;
    }

    public boolean isOpen() {
        return open;
    }

    @Override
    public boolean send(EdrakEvent event) {
        return write(EVENT, event);
    }

    /** Anything else the watcher should see — a turn, a notice about what is not recorded. */
    public boolean write(String name, Object body) {
        if (!open) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(body)));
            return true;
        } catch (IOException | RuntimeException gone) {
            open = false;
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
            return true;
        } catch (IOException | RuntimeException gone) {
            open = false;
            return false;
        }
    }
}
