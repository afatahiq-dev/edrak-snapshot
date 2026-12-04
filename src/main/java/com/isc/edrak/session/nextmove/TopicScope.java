package com.isc.edrak.session.nextmove;

import com.isc.edrak.session.settled.TopicSpans;
import com.isc.edrak.session.topic.Topic;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which of a conversation's moves belong to its current topic (ADR-079 part 3).
 *
 * <p>SES-00000995: the person moved from game codes to food and clothing surplus at turn 167, and for twenty minutes
 * every sync still directed the agent to propose «للشباب اللي يلعبون الألعاب», to settle a contradiction about video
 * prices, and to ask about Helix's game suggestions. A move rests on evidence; when all of it was said before the
 * topic began ({@link Topic#since()}), or it was raised before the shift was recorded ({@link Topic#shiftedAt()}),
 * the move belongs to the old topic and is not directed while the new one stands. Nothing is deleted: the old asks
 * stay on the record, and a later topic that returns to them finds them there.
 *
 * <p>Cheap, for the sync's 50 ms budget: a turn's sequence and a Helix request's time never change, so each is read
 * once — one indexed query for every ref not yet known — and remembered for the topic's version. A new version starts
 * with an empty memory.
 */
final class TopicScope {

    /** Past this many remembered refs a session's memory starts again: a long conversation must not grow it forever. */
    private static final int REMEMBERED = 4_000;
    private static final Long UNKNOWN = -1L;

    /** The opening topic, or no topic known: every move belongs to it. */
    static final TopicScope WHOLE = new TopicScope(null, null, 0, null, null);

    /** What one topic version of one session has already read. */
    static final class Memo {
        final int version;
        /** A turn ref's sequence; {@link #UNKNOWN} when the session holds no such turn. */
        final Map<String, Long> sequences = new ConcurrentHashMap<>();
        /** When a Helix request was made, or an intervention raised (keyed {@code I:<id>}); EPOCH when unknown. */
        final Map<String, Instant> raised = new ConcurrentHashMap<>();
        /** Which turns belong to the current topic, as the digest reads them; read once per version. */
        volatile TopicSpans spans;

        Memo(int version) {
            this.version = version;
        }
    }

    private final JdbcTemplate jdbc;
    private final UUID sessionId;
    private final long since;
    private final Instant shiftedAt;
    private final Memo memo;

    private TopicScope(JdbcTemplate jdbc, UUID sessionId, long since, Instant shiftedAt, Memo memo) {
        this.jdbc = jdbc;
        this.sessionId = sessionId;
        this.since = since;
        this.shiftedAt = shiftedAt;
        this.memo = memo;
    }

    /** The scope of {@code topic}: the whole conversation while it is the opening topic. */
    static TopicScope of(JdbcTemplate jdbc, UUID sessionId, Topic topic, Memo memo) {
        if (topic == null || topic.opening() || (topic.since() <= 0 && topic.shiftedAt() == null)) {
            return WHOLE;
        }
        if (memo.sequences.size() + memo.raised.size() > REMEMBERED) {
            memo.sequences.clear();
            memo.raised.clear();
        }
        return new TopicScope(jdbc, sessionId, topic.since(), topic.shiftedAt(), memo);
    }

    /** Whether every move belongs: the conversation is still on its opening topic. */
    boolean whole() {
        return memo == null;
    }

    /**
     * Whether evidence that names these turns was all said under another topic: at least one of them is known, and
     * the latest known does not belong to the current topic. Refs the session does not hold say nothing either way.
     *
     * <p>Which turns belong is the digest's rule ({@link TopicSpans}): a topic the person went back to brings its
     * turns back with it, so the moves and the digest never disagree about what the conversation is on. Without the
     * spans (a caller that has none), a turn before {@code since} is another topic's.
     */
    boolean saidBefore(Collection<String> turnRefs) {
        if (whole() || turnRefs == null || turnRefs.isEmpty()) {
            return false;
        }
        var missing = turnRefs.stream().filter(r -> r != null && !memo.sequences.containsKey(r)).distinct().toList();
        if (!missing.isEmpty()) {
            jdbc.query("select turn_ref, sequence from agent_session_turn where session_id = ? and turn_ref = any(?)",
                    rs -> {
                        memo.sequences.put(rs.getString(1), rs.getLong(2));
                    }, sessionId, missing.toArray(String[]::new));
            missing.forEach(r -> memo.sequences.putIfAbsent(r, UNKNOWN));
        }
        var latest = UNKNOWN;
        for (var ref : turnRefs) {
            var at = ref == null ? null : memo.sequences.get(ref);
            if (at != null && at > latest) {
                latest = at;
            }
        }
        if (latest < 0) {
            return false;
        }
        var spans = memo.spans;
        return spans == null ? latest < since : !spans.current(latest);
    }

    /** Whether evidence names any turn the session holds: else {@link #saidBefore} cannot tell. */
    boolean known(Collection<String> turnRefs) {
        if (whole() || turnRefs == null) {
            return false;
        }
        saidBefore(turnRefs);
        return turnRefs.stream().anyMatch(r -> r != null && memo.sequences.getOrDefault(r, UNKNOWN) >= 0);
    }

    /** Whether something was raised before the shift was recorded. */
    boolean raisedBefore(Instant at) {
        return !whole() && shiftedAt != null && at != null && at.isBefore(shiftedAt);
    }

    /**
     * Whether Helix was asked before the shift: its request ({@code enrichment_request.requested_at}). Defensive —
     * {@code NextMoveGround} already reads only the current topic's — and read once per request.
     */
    boolean requestedBefore(String enrichmentRef, Collection<String> alsoRead) {
        if (whole() || shiftedAt == null || enrichmentRef == null) {
            return false;
        }
        if (!memo.raised.containsKey(enrichmentRef)) {
            var refs = alsoRead.stream().filter(r -> r != null && !memo.raised.containsKey(r)).distinct().toList();
            jdbc.query("select public_id, requested_at from enrichment_request where public_id = any(?)", rs -> {
                var at = rs.getTimestamp(2);
                memo.raised.put(rs.getString(1), at == null ? Instant.EPOCH : at.toInstant());
            }, (Object) refs.toArray(String[]::new));
            refs.forEach(r -> memo.raised.putIfAbsent(r, Instant.EPOCH));
            memo.raised.putIfAbsent(enrichmentRef, Instant.EPOCH);
        }
        var at = memo.raised.get(enrichmentRef);
        return at != null && !Instant.EPOCH.equals(at) && at.isBefore(shiftedAt);
    }

    /** Whether the intervention was raised before the shift, read from the session's log once. */
    boolean interventionBefore(String interventionId) {
        if (whole() || shiftedAt == null || interventionId == null) {
            return false;
        }
        var at = memo.raised.computeIfAbsent("I:" + interventionId, k -> {
            var rows = jdbc.queryForList("select created_at from agent_session_event where session_id = ? "
                    + "and event_type = 'INTERVENTION' and payload ->> 'interventionId' = ? order by sequence limit 1",
                    Timestamp.class, sessionId, interventionId);
            return rows.isEmpty() || rows.getFirst() == null ? Instant.EPOCH : rows.getFirst().toInstant();
        });
        return !Instant.EPOCH.equals(at) && at.isBefore(shiftedAt);
    }

    long since() {
        return since;
    }

    Instant shiftedAt() {
        return shiftedAt;
    }
}
