package com.isc.edrak.wire;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The wire, as it happens, to whoever is watching the console.
 *
 * <p>Pushed from the writer after a batch is on the record, never from the
 * request path: a validator's open tab must not be able to slow a tool call
 * down, which would be the capture affecting the thing it captures by a longer
 * route than a database insert.
 *
 * <p>Only the line is pushed, not the bodies. A packet list is read by
 * scanning and then opening the one that matters, and streaming every payload
 * to every watcher would send megabytes a second to a browser nobody is
 * looking at — EdrakQi pushed 30.5 M characters into one agent's sessions in
 * three weeks. The bodies are one click away over the ordinary read.
 */
@Component
public class WireLive {

    private static final Logger log = LoggerFactory.getLogger(WireLive.class);

    public static final String EVENT = "edrak_wire";

    private final ObjectMapper json;
    private final CopyOnWriteArrayList<Watcher> watching = new CopyOnWriteArrayList<>();

    public WireLive(ObjectMapper json) {
        this.json = json;
    }

    /**
     * A console watching the wire. Filters are applied here so a browser is not sent what it did not ask for, and
     * {@code reach} so it is not sent what it may not read (ADR-092): a person given the wire of named agents is sent
     * their rows only, whatever they filter by. A null reach is everything, as a validator reads it.
     */
    public record Filter(String agentId, String toolName, String sessionPublicId, boolean failedOnly,
                         String channel, WireAccess.Reach reach) {

        public Filter(String agentId, String toolName, String sessionPublicId, boolean failedOnly, String channel) {
            this(agentId, toolName, sessionPublicId, failedOnly, channel, null);
        }

        boolean admits(WireRow row) {
            if (reach != null && !reach.admits(row.agentId(), row.endpointName())) {
                return false;
            }
            if (channel != null && !channel.isBlank() && !channel.equals(row.channel())) {
                return false;
            }
            if (agentId != null && !agentId.isBlank() && !names(agentId.trim(), row)) {
                return false;
            }
            if (toolName != null && !toolName.isBlank() && !toolName.equals(row.toolName())) {
                return false;
            }
            if (sessionPublicId != null && !sessionPublicId.isBlank()
                    && !sessionPublicId.equals(row.sessionPublicId())) {
                return false;
            }
            return !failedOnly || !"ANSWERED".equals(row.outcome());
        }

        /** The party on either side, as the list reads it: the calling agent or the endpoint consulted. */
        private static boolean names(String party, WireRow row) {
            return party.equalsIgnoreCase(row.agentId()) || party.equalsIgnoreCase(row.endpointName());
        }
    }

    /** @param subject who is watching, so a change to their grant can close what they hold open */
    private record Watcher(SseEmitter emitter, Filter filter, String subject) {
    }

    public SseEmitter open(SseEmitter emitter, Filter filter) {
        return open(emitter, filter, null);
    }

    public SseEmitter open(SseEmitter emitter, Filter filter, String subject) {
        var watcher = new Watcher(emitter, filter, subject);
        watching.add(watcher);
        Runnable gone = () -> watching.remove(watcher);
        emitter.onCompletion(gone);
        emitter.onTimeout(gone);
        emitter.onError(e -> gone.run());
        return emitter;
    }

    public int watchers() {
        return watching.size();
    }

    /**
     * Closes every stream this person holds open (ADR-092): their grant was changed or taken back. Each stream's
     * filter was decided under the grant as it stood, so it is ended rather than left sending under the old one; the
     * console reopens it, and the reopening is decided again. On this instance only: a stream held on another one
     * ends at its timeout, and every list and read there is already decided afresh.
     *
     * @return how many were closed
     */
    public int closeFor(String subject) {
        if (subject == null) {
            return 0;
        }
        var closed = 0;
        for (var watcher : watching) {
            if (subject.equals(watcher.subject()) && watching.remove(watcher)) {
                closed++;
                try {
                    watcher.emitter().complete();
                } catch (RuntimeException gone) {
                    log.debug("A wire watcher was already gone: {}", gone.getMessage());
                }
            }
        }
        return closed;
    }

    /** A batch has been written. Tell whoever asked for it. */
    void arrived(List<WireRow> rows) {
        if (watching.isEmpty()) {
            return;
        }
        for (var watcher : watching) {
            for (var row : rows) {
                if (!watcher.filter().admits(row)) {
                    continue;
                }
                if (!send(watcher, row)) {
                    watching.remove(watcher);
                    break;
                }
            }
        }
    }

    private boolean send(Watcher watcher, WireRow row) {
        try {
            watcher.emitter().send(SseEmitter.event().name(EVENT).data(json.writeValueAsString(line(row))));
            return true;
        } catch (IOException | RuntimeException gone) {
            log.debug("A wire watcher is gone: {}", gone.getMessage());
            return false;
        }
    }

    /** The line, without the bodies — the same shape the list endpoint returns. */
    private static java.util.Map<String, Object> line(WireRow row) {
        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("id", row.id().toString());
        out.put("at", row.occurredAt().toString());
        out.put("channel", row.channel());
        out.put("direction", row.direction());
        out.put("toolName", row.toolName());
        out.put("callerSubject", row.callerSubject());
        out.put("actorType", row.actorType());
        out.put("agentId", row.agentId());
        out.put("sessionId", row.sessionPublicId());
        out.put("mcpSessionId", row.mcpSessionId());
        out.put("endpointName", row.endpointName());
        out.put("outcome", row.outcome());
        out.put("statusCode", row.statusCode());
        out.put("errorText", row.errorText());
        out.put("durationMs", row.durationMs());
        out.put("requestBytes", row.requestBytes());
        out.put("responseBytes", row.responseBytes());
        out.put("truncated", row.truncated());
        return out;
    }
}
