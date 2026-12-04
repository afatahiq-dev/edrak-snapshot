package com.isc.edrak.session.delivery;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Which MCP sessions the Streamable HTTP transport holds, and which of them
 * hold an open listening stream — what a push needs to know before it may
 * call itself sent.
 *
 * <p>The transport cannot say. {@code notifyClient} answers an empty success
 * for a session id it does not know (after every restart, after the client's
 * DELETE), and its listening stream swallows a failed write; so a push to a
 * dead connection was counted delivered, heard on the wire as ANSWERED, and
 * retried never (17 October 2026). This is told what happened on the endpoint
 * by {@link McpSessionFilter}, which sees every request: the session id an
 * initialize answered with, a DELETE, a 404 for an id the transport has
 * forgotten, a listening GET opened, its end, and any write on it that failed.
 *
 * <p>In memory, as the transport's own sessions are: a restart forgets both
 * together, and a session nobody here has seen is a session that is gone.
 *
 * <p>It also knows which requests on a session are still being answered
 * ({@link #answering}), so that what EdrakQi pushes about a conversation can
 * wait until the call that opened it has been answered
 * ({@link #afterAnswersInFlight}).
 */
@Component
public class McpSessionRegistry {

    /** How far a push to one MCP session can get. */
    public enum Reach {
        /** The session is held and a listening stream is open on it. */
        OPEN,
        /** The session is held; no listening stream is open, so nothing pushed would arrive. */
        NO_STREAM,
        /** The transport does not hold the session: never seen, deleted, or forgotten by a restart. */
        GONE
    }

    /** One listening GET: open until its request ends, or until a write on it fails. */
    public static final class Stream {

        private volatile boolean open = true;
        private volatile long failedWrites;

        public boolean open() {
            return open;
        }

        /** Writes that failed on this stream so far; a send compares it before and after. */
        public long failedWrites() {
            return failedWrites;
        }

        void writeFailed() {
            failedWrites++;
            open = false;
        }

        void ended() {
            open = false;
        }
    }

    private final Map<String, AtomicReference<Stream>> sessions = new ConcurrentHashMap<>();

    /**
     * The longest anything waits on {@link #afterAnswersInFlight}: an answer
     * whose end this registry never heard (a container that dropped the
     * request's completion) must not hold a conversation's pushes for ever.
     * The events are never lost either way — they wait on the durable log.
     */
    static final Duration LONGEST_WAIT = Duration.ofSeconds(10);

    /** The requests on each MCP session not yet answered: a POST, from the filter seeing it to its response ending. */
    private final Map<String, Set<CompletableFuture<Void>>> answering = new ConcurrentHashMap<>();

    /** An initialize answered with this session id. */
    public void created(String mcpSessionId) {
        if (mcpSessionId != null) {
            sessions.putIfAbsent(mcpSessionId, new AtomicReference<>());
        }
    }

    /** The client deleted the session, or the transport answered 404 for it. */
    public void gone(String mcpSessionId) {
        if (mcpSessionId != null) {
            var held = sessions.remove(mcpSessionId);
            if (held != null && held.get() != null) {
                held.get().ended();
            }
        }
    }

    /**
     * A listening GET was opened. It replaces the one before, as it does in the
     * transport, which sends only on the newest.
     */
    public Stream streamOpened(String mcpSessionId) {
        var stream = new Stream();
        var previous = sessions.computeIfAbsent(mcpSessionId, k -> new AtomicReference<>()).getAndSet(stream);
        if (previous != null) {
            previous.ended();
        }
        return stream;
    }

    /** The listening GET ended — completed, timed out or errored. A newer stream is left alone. */
    public void streamEnded(String mcpSessionId, Stream stream) {
        stream.ended();
        var held = sessions.get(mcpSessionId);
        if (held != null) {
            held.compareAndSet(stream, null);
        }
    }

    /**
     * A request on the session is being answered; complete the future when its
     * response has ended. Called by {@link McpSessionFilter} for every POST
     * that names a session.
     */
    public CompletableFuture<Void> answering(String mcpSessionId) {
        var answer = new CompletableFuture<Void>();
        if (mcpSessionId == null) {
            return answer;
        }
        answering.computeIfAbsent(mcpSessionId, k -> ConcurrentHashMap.newKeySet()).add(answer);
        answer.whenComplete((done, failed) -> answering.computeIfPresent(mcpSessionId, (k, inFlight) -> {
            inFlight.remove(answer);
            return inFlight.isEmpty() ? null : inFlight;
        }));
        return answer;
    }

    /**
     * Runs {@code then} once every request on the session that is being
     * answered now has been answered — at once when none is, and after
     * {@link #LONGEST_WAIT} at the latest.
     *
     * <p>This is how {@code relationship_open} reaches the agent before any
     * event of the conversation it opened (Nawaar, 22 October 2026). The tool
     * binds the conversation's push channel while its own answer is still
     * being written, and the events open itself raised were pushed at once, on
     * the listening stream — so the agent heard of {@code SES-…} before it was
     * told it existed. Called from inside that tool, the call it is in is one
     * of the requests in flight, so {@code then} — releasing the channel —
     * waits for the answer. A request that began later is not waited for.
     */
    public void afterAnswersInFlight(String mcpSessionId, Runnable then) {
        var inFlight = mcpSessionId == null ? null : answering.get(mcpSessionId);
        if (inFlight == null || inFlight.isEmpty()) {
            then.run();
            return;
        }
        CompletableFuture.allOf(inFlight.toArray(CompletableFuture[]::new))
                .completeOnTimeout(null, LONGEST_WAIT.toMillis(), TimeUnit.MILLISECONDS)
                .whenComplete((done, failed) -> then.run());
    }

    public Reach reach(String mcpSessionId) {
        var held = mcpSessionId == null ? null : sessions.get(mcpSessionId);
        if (held == null) {
            return Reach.GONE;
        }
        var stream = held.get();
        return stream != null && stream.open() ? Reach.OPEN : Reach.NO_STREAM;
    }

    /** The open listening stream on the session, or null. */
    public Stream stream(String mcpSessionId) {
        var held = mcpSessionId == null ? null : sessions.get(mcpSessionId);
        var stream = held == null ? null : held.get();
        return stream != null && stream.open() ? stream : null;
    }
}
