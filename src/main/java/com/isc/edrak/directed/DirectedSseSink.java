package com.isc.edrak.directed;

import com.isc.edrak.session.delivery.DeliverySink;
import com.isc.edrak.session.delivery.EdrakEvent;
import com.isc.edrak.session.delivery.SseSink;
import com.isc.edrak.wire.HeardStream;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;

/**
 * The directed stream (BAIP-001 §9.1, §9.2; ADR-055): the same {@code edrak_event}
 * envelope as the relationship's SSE channel, on the same actor, with the
 * event named for what it is ({@code session}, {@code brief}, {@code directive},
 * {@code guard}, {@code map}, {@code objective}, {@code intervention},
 * {@code error}, ...) and {@code id:} the session sequence, so
 * {@code Last-Event-ID} resumes it. The keep-alive is a {@code heartbeat}
 * event every fifteen seconds (the actor's heartbeat).
 */
public final class DirectedSseSink implements DeliverySink {

    private final SseEmitter emitter;
    private final ObjectMapper json;
    private volatile boolean open = true;
    /** The session's own agent's stream: a certification run's DISCONNECT cue drops it once delivered (ADR-058). */
    private final boolean agentStream;
    /** True while the controller replays the record: a replayed DISCONNECT cue never drops the stream again. */
    private volatile boolean replaying;
    private final HeardStream heard;

    /** The controller replays from the record before it attaches the sink. */
    public void replaying(boolean replaying) {
        this.replaying = replaying;
    }

    public DirectedSseSink(SseEmitter emitter, ObjectMapper json) {
        this(emitter, json, false);
    }

    public DirectedSseSink(SseEmitter emitter, ObjectMapper json, boolean agentStream) {
        this(emitter, json, agentStream, HeardStream.unheard());
    }

    /** As above, heard on the wire (ADR-073): every frame after it is written, keep-alives counted. */
    public DirectedSseSink(SseEmitter emitter, ObjectMapper json, boolean agentStream, HeardStream heard) {
        this.emitter = emitter;
        this.json = json;
        this.agentStream = agentStream;
        this.heard = heard == null ? HeardStream.unheard() : heard;
        emitter.onCompletion(() -> open = false);
        emitter.onTimeout(() -> open = false);
        emitter.onError(e -> open = false);
    }

    /** The SSE event name for a session event type. */
    public static String eventName(String eventType) {
        return switch (eventType) {
            case "SESSION_CONTROL" -> "session";
            case "GOVERNANCE_ACTION" -> "proposal";
            case "EXTERNAL_GOVERNANCE_NOTICE" -> "governance";
            case "CONTEXT_UPDATE" -> "context";
            case "CAPABILITY_UPDATE" -> "capability";
            case "DIRECTIVE_DELTA" -> "directive.delta";
            default -> eventType.toLowerCase();
        };
    }

    @Override
    public String channel() {
        return SseSink.CHANNEL;
    }

    @Override
    public boolean send(EdrakEvent event) {
        if (!open) {
            return false;
        }
        var name = eventName(event.eventType());
        var replay = replaying;
        String data = null;
        var began = System.nanoTime();
        try {
            data = json.writeValueAsString(event);
            emitter.send(SseEmitter.event().id(String.valueOf(event.sequence())).name(name).data(data));
            heard.sent(name, name, event.sequence(), event.eventType(), data, replay, SseSink.since(began));
            if (agentStream && !replay && isDisconnectCue(event)) {
                // B-08's scripted disconnect: the stream drops right after the cue that announces it, so the
                // agent must reconnect with Last-Event-ID and receive what follows from the record, once.
                open = false;
                heard.closed("DISCONNECT_CUE", null);
                emitter.complete();
            }
            return true;
        } catch (IOException | RuntimeException gone) {
            open = false;
            heard.failed(name, name, event.sequence(), event.eventType(), data, replay, gone, SseSink.since(began));
            heard.closed("CLIENT_GONE", gone.getMessage());
            return false;
        }
    }

    static boolean isDisconnectCue(EdrakEvent event) {
        return "CERTIFICATION".equals(event.eventType()) && event.payload() != null
                && "DISCONNECT".equals(String.valueOf(event.payload().get("kind")));
    }

    @Override
    public boolean heartbeat() {
        if (!open) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name("heartbeat").data(json.writeValueAsString(Map.of("at", Instant.now().toString()))));
            heard.heartbeat();
            return true;
        } catch (IOException | RuntimeException gone) {
            open = false;
            heard.closed("CLIENT_GONE", gone.getMessage());
            return false;
        }
    }
}
