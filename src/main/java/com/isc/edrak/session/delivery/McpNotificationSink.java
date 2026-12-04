package com.isc.edrak.session.delivery;

import com.isc.edrak.wire.HeardStream;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The primary channel of ARP-001 v1.1 §12 (ruling 3): a server→client
 * notification on the agent's persistent Streamable HTTP relationship. The
 * method is {@value #METHOD}; the params are the {@code edrak_event}
 * envelope. The notification reaches the client on its standalone listening
 * stream; an agent that has not opened one misses it live and gets it on
 * resume, from the log.
 *
 * <p>Sent means written to an open listening stream, and nothing less. The
 * transport's own word is not enough: it answers success for an MCP session
 * it no longer holds (after a restart, after the client's DELETE) and
 * swallows a write that failed on a broken stream, so a push into a dead
 * connection used to count as delivered, be heard as ANSWERED and never be
 * retried (17 October 2026). Before sending, the sink asks
 * {@link McpSessionRegistry} whether the session is held and has a listening
 * stream open, and after it, whether a write on that stream failed meanwhile.
 * A session that is gone detaches its sink ({@code onGone}): the actor stops
 * pushing into it, the event waits in the durable log, and the next open or
 * resume binds a fresh sink.
 *
 * <p>Each notification is heard on the wire as an MCP OUTBOUND row (ADR-073):
 * ANSWERED once it is written to an open stream; FAILED, once and not on every
 * retry, with the reason in plain words when it was not. The data kept is the
 * JSON-RPC notification as EdrakQi's mapper writes it — the transport
 * serialises with its own mapper, so the bytes on the socket may order fields
 * differently, and say the same.
 *
 * <p>A sink can be bound {@linkplain #hold() held}: it takes nothing until it
 * is {@linkplain #release() released}, and an event offered meanwhile stays
 * pending in the actor, unheard on the wire, since nothing was attempted. That
 * is how a sink bound inside {@code relationship_open} or
 * {@code relationship_resume} waits for that call's answer to reach the agent
 * before the first event of the conversation does.
 */
public final class McpNotificationSink implements DeliverySink {

    public static final String CHANNEL = "MCP_NOTIFICATIONS";
    public static final String METHOD = "notifications/edrak/event";
    /** A directed session's events (BAIP-001 §9.1, ADR-055): the same envelope under its own method. */
    public static final String METHOD_DIRECTIVE = "notifications/edrak/directive";
    static final Duration SEND_TIMEOUT = Duration.ofSeconds(3);
    static final String GONE = "the MCP session is gone";
    static final String NO_STREAM = "no listening stream is open";
    static final String BROKE = "the listening stream broke while the notification was written";

    private final WebMvcStreamableServerTransportProvider transport;
    private final String mcpSessionId;
    private final String method;
    private final ObjectMapper json;
    private final HeardStream heard;
    private final McpSessionRegistry streams;
    private final Runnable onGone;
    private final AtomicBoolean gone = new AtomicBoolean();
    private final AtomicBoolean held = new AtomicBoolean();

    public McpNotificationSink(WebMvcStreamableServerTransportProvider transport, String mcpSessionId) {
        this(transport, mcpSessionId, METHOD);
    }

    public McpNotificationSink(WebMvcStreamableServerTransportProvider transport, String mcpSessionId, String method) {
        this(transport, mcpSessionId, method, null, HeardStream.unheard());
    }

    /** Without a registry the transport's word is taken: for tests of the envelope and the wire only. */
    public McpNotificationSink(WebMvcStreamableServerTransportProvider transport, String mcpSessionId, String method,
                               ObjectMapper json, HeardStream heard) {
        this(transport, mcpSessionId, method, json, heard, null, null);
    }

    /**
     * The sink as a relationship binds it: {@code streams} says whether the
     * session can be reached, and {@code onGone} runs once when it cannot be
     * any more — detaching this sink.
     */
    public McpNotificationSink(WebMvcStreamableServerTransportProvider transport, String mcpSessionId, String method,
                               ObjectMapper json, HeardStream heard, McpSessionRegistry streams, Runnable onGone) {
        this.transport = transport;
        this.mcpSessionId = mcpSessionId;
        this.method = method == null ? METHOD : method;
        this.json = json;
        this.heard = heard == null || json == null ? HeardStream.unheard() : heard;
        this.streams = streams;
        this.onGone = onGone;
    }

    /** Takes nothing until {@link #release()}. */
    public McpNotificationSink hold() {
        held.set(true);
        return this;
    }

    /** Takes events from now on. */
    public void release() {
        held.set(false);
    }

    public boolean held() {
        return held.get();
    }

    public String mcpSessionId() {
        return mcpSessionId;
    }

    public String method() {
        return method;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public boolean send(EdrakEvent event) {
        if (held.get()) {
            return false;
        }
        var began = System.nanoTime();
        McpSessionRegistry.Stream stream = null;
        long failedBefore = 0;
        if (streams != null) {
            var reach = streams.reach(mcpSessionId);
            if (reach != McpSessionRegistry.Reach.OPEN) {
                heard.refused(event.eventType(), method, event.sequence(), event.eventType(), asSent(event), false,
                        reach == McpSessionRegistry.Reach.GONE ? GONE : NO_STREAM, SseSink.since(began));
                if (reach == McpSessionRegistry.Reach.GONE) {
                    gone();
                }
                return false;
            }
            stream = streams.stream(mcpSessionId);
            failedBefore = stream == null ? 0 : stream.failedWrites();
        }
        try {
            transport.notifyClient(mcpSessionId, method, event).block(SEND_TIMEOUT);
        } catch (RuntimeException notNow) {
            heard.failed(event.eventType(), method, event.sequence(), event.eventType(), asSent(event), false,
                    notNow, SseSink.since(began));
            return false;
        }
        if (streams != null && (stream == null || !stream.open() || stream.failedWrites() != failedBefore)) {
            // The transport took it and the stream did not: the write failed, or
            // the stream ended under it. Not sent, whatever the transport said.
            heard.refused(event.eventType(), method, event.sequence(), event.eventType(), asSent(event), false,
                    streams.reach(mcpSessionId) == McpSessionRegistry.Reach.GONE ? GONE : BROKE, SseSink.since(began));
            if (streams.reach(mcpSessionId) == McpSessionRegistry.Reach.GONE) {
                gone();
            }
            return false;
        }
        heard.sent(event.eventType(), method, event.sequence(), event.eventType(), asSent(event), false,
                SseSink.since(began));
        return true;
    }

    /** A session the transport no longer holds is gone for good; its sink goes with it. */
    @Override
    public boolean heartbeat() {
        if (streams != null && streams.reach(mcpSessionId) == McpSessionRegistry.Reach.GONE) {
            gone.set(true);
            return false;
        }
        return true;
    }

    private void gone() {
        if (gone.compareAndSet(false, true) && onGone != null) {
            try {
                onGone.run();
            } catch (RuntimeException ignored) {
                // Detaching is housekeeping; the heartbeat drops a sink that stays.
            }
        }
    }

    /** The notification as it went out, for the wire; only built when somebody hears it. */
    private String asSent(EdrakEvent event) {
        if (!heard.heard()) {
            return null;
        }
        try {
            var notification = new java.util.LinkedHashMap<String, Object>();
            notification.put("jsonrpc", "2.0");
            notification.put("method", method);
            notification.put("params", event);
            return json.writeValueAsString(notification);
        } catch (RuntimeException unwritable) {
            return null;
        }
    }
}
