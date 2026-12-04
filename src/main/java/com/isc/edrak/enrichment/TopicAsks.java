package com.isc.edrak.enrichment;

import com.isc.edrak.session.topic.Topic;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Which background requests were asked under which topic of a conversation (ADR-079 part 4). One rule, read alike by
 * the per-topic cap, the next move's Helix suggestions and the context package, so the three never disagree about
 * what belongs to the topic the conversation is on now.
 *
 * <p>A background request names its topic in {@code input->>'topicVersion'}. Requests from before V119 name none:
 * they were asked under the opening topic, unless they were asked after a shift was recorded (an instance not yet
 * upgraded), and then they belong to the topic in force when they were asked.
 */
public final class TopicAsks {

    /** The input key naming the topic version a background request was asked under. */
    public static final String VERSION = "topicVersion";
    /** The input key carrying the topic's subject, on an ask about the conversation itself after a shift. */
    public static final String SUBJECT = "subject";

    private TopicAsks() {
    }

    /**
     * A SQL condition, on the {@code enrichment_request} aliased {@code r}, that holds for requests asked under
     * {@code topic}; bind {@link #args(Topic)} in its place. For the opening topic it holds for every request that
     * names version 1 or none.
     */
    public static String condition(String r) {
        // Never null, so it can be selected as well as filtered on.
        return "(coalesce(" + r + ".input ->> '" + VERSION + "' = ?, false) or (" + r + ".input ->> '" + VERSION
                + "' is null and " + r + ".requested_at >= ?))";
    }

    /** The values {@link #condition} binds, in order. */
    public static List<Object> args(Topic topic) {
        // Before the first shift nothing is too early; after one, an unnamed request belongs here only when it was
        // asked after the shift.
        var from = topic.opening() || topic.shiftedAt() == null ? Instant.EPOCH : topic.shiftedAt();
        return List.of(String.valueOf(topic.version()), Timestamp.from(from));
    }
}
