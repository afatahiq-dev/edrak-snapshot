package com.isc.edrak.session.delivery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Who is reading a conversation as it happens.
 *
 * <p>A validator following a live session needs two things the agent's own
 * channel does not carry together: the events EdrakQi pushes, and the turns the
 * agent syncs. The first arrive through the delivery actor, because an
 * {@link ObserverSink} registered with {@link DeliverySinks} receives every
 * flush; the second never touch that path at all — {@code sync} records turns
 * and emits nothing — so they arrive here after their transaction commits.
 *
 * <p>Everything about this class is arranged so that watching changes nothing.
 * The sink does not count toward delivery, no event type is added to the log,
 * and the agent's delivery status does not mention the watcher. The one thing
 * watching does leave is a record of itself, which is the obligation ADR-049
 * attaches to reading across principals — and that is written by the controller
 * that opens the watch, not here, because a read that cannot be audited must
 * not be served and this class has no authority to decide that.
 */
@Component
public class SessionWatch {

    private static final Logger log = LoggerFactory.getLogger(SessionWatch.class);

    private final DeliverySinks sinks;
    private final ObjectMapper json;
    private final Map<String, List<ObserverSink>> watching = new ConcurrentHashMap<>();

    public SessionWatch(DeliverySinks sinks, ObjectMapper json) {
        this.sinks = sinks;
        this.json = json;
    }

    /**
     * Starts observing one conversation.
     *
     * <p>The caller replays from the record first and only then opens the
     * watch, exactly as the agent's own stream does, so nothing written between
     * the replay and the attach is missed. The sink is registered with the
     * ordinary delivery sinks because that is what makes the actor flush to it
     * — it simply does not settle anything when it does.
     */
    public ObserverSink open(String sessionPublicId, SseEmitter emitter) {
        var sink = new ObserverSink(emitter, json);
        watching.computeIfAbsent(sessionPublicId, k -> new CopyOnWriteArrayList<>()).add(sink);
        sinks.attach(sessionPublicId, sink);
        return sink;
    }

    public void close(String sessionPublicId, ObserverSink sink) {
        sinks.detach(sessionPublicId, sink);
        var open = watching.get(sessionPublicId);
        if (open != null) {
            open.remove(sink);
            if (open.isEmpty()) {
                watching.remove(sessionPublicId);
            }
        }
    }

    /** How many people are reading this conversation right now. */
    public int readers(String sessionPublicId) {
        var open = watching.get(sessionPublicId);
        return open == null ? 0 : (int) open.stream().filter(ObserverSink::isOpen).count();
    }

    /** The turns of a committed sync, to whoever is watching and nobody else. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTurns(TurnsRecorded recorded) {
        var open = watching.get(recorded.sessionPublicId());
        if (open == null || open.isEmpty() || recorded.turns().isEmpty()) {
            return;
        }
        for (var sink : open) {
            for (var turn : recorded.turns()) {
                if (!sink.write("edrak_turn_observed", turn)) {
                    // The reader closed the tab. Nothing to recover: the turn is
                    // on the record and the next watch replays it.
                    log.debug("A watcher of {} is gone; dropping its copy of turn {}.",
                            recorded.sessionPublicId(), turn.sequence());
                    break;
                }
            }
        }
    }
}
