package com.isc.edrak.session.settled;

import com.isc.edrak.directed.Phrases;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.topic.Topic;
import com.isc.edrak.session.topic.TopicStore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which turns of a conversation belong to the topic it is on now (ADR-079, part on what is recorded and settled).
 * Each topic version spans the turns from its {@code since} up to the next version's; the current topic spans from
 * its {@code since} on. A version whose subject is the current one's again (the person went back to it) belongs to
 * the current topic too, so what was said there comes back: the digest's points, the words still to be proposed.
 *
 * <p>Two subjects are the same topic when they share telling words: at least one, and at least half of the shorter
 * subject's. A shorter subject the person names on the way back («الألعاب») matches the long purpose the session
 * opened on. A subject the digest's model labelled in English never matches an Arabic one; its turns stay dormant.
 *
 * <p>Read from the topic's history, one indexed read; {@link #whole()} while the conversation is on its opening topic.
 */
public final class TopicSpans {

    private record Span(long from, long to, int group) {
    }

    private static final TopicSpans WHOLE = new TopicSpans(List.of(new Span(0, Long.MAX_VALUE, 1)), 1, 0);
    /** Words too common to say two subjects are one. */
    private static final Set<String> COMMON = Set.of("the", "and", "for", "with", "about", "اريد", "عن", "هذا",
            "هذه", "مال", "حول", "فهم", "حاجه");

    private final List<Span> spans;
    private final int current;
    private final long since;

    private TopicSpans(List<Span> spans, int current, long since) {
        this.spans = spans;
        this.current = current;
        this.since = since;
    }

    /** One topic, every turn in it: the opening topic, or nothing follows topics here. */
    public static TopicSpans whole() {
        return WHOLE;
    }

    /** The spans of the session's topics, as {@code topics} records them; {@link #whole()} when nothing does. */
    public static TopicSpans of(ConversationTopics topics, AgentSession session) {
        if (topics == null || session == null) {
            return WHOLE;
        }
        var topic = topics.current(session);
        if (topic == null || topic.opening()) {
            return WHOLE;
        }
        return of(openingSubject(session), topics.history(session), topic);
    }

    /**
     * The spans from the opening subject and the recorded shifts, up to and including {@code topic}.
     *
     * @param openingSubject what the session opened on (its purpose, else its business objective); may be null
     * @param history        every recorded shift, oldest first
     * @param topic          the current topic
     */
    static TopicSpans of(String openingSubject, List<TopicStore.Row> history, Topic topic) {
        if (topic == null || topic.opening()) {
            return WHOLE;
        }
        record Version(int version, String subject, long since) {
        }
        var versions = new ArrayList<Version>();
        versions.add(new Version(Topic.OPENING_VERSION, openingSubject, 0));
        for (var row : history) {
            if (row.version() > Topic.OPENING_VERSION && row.version() <= topic.version()
                    && row.since() >= versions.getLast().since()) {
                versions.add(new Version(row.version(), row.subject(), row.since()));
            }
        }
        if (versions.getLast().version() != topic.version()) {
            // The memory saw the shift before this read of the history did: the topic itself says where it began.
            versions.add(new Version(topic.version(), topic.subject(), topic.since()));
        }
        var spans = new ArrayList<Span>();
        for (var i = 0; i < versions.size(); i++) {
            var v = versions.get(i);
            var group = v.version();
            for (var j = 0; j < i; j++) {
                if (sameSubject(versions.get(j).subject(), v.subject())) {
                    group = spans.get(j).group();
                    break;
                }
            }
            var to = i + 1 < versions.size() ? versions.get(i + 1).since() : Long.MAX_VALUE;
            spans.add(new Span(v.since(), to, group));
        }
        return new TopicSpans(List.copyOf(spans), spans.getLast().group(), versions.getLast().since());
    }

    /** Where the current topic began: 0 for the opening topic. */
    public long since() {
        return since;
    }

    /** Whether the turn at {@code sequence} belongs to the current topic. */
    public boolean current(long sequence) {
        return group(sequence) == current;
    }

    /** Whether two turns belong to the same topic. */
    public boolean together(long a, long b) {
        return group(a) == group(b);
    }

    /** The topic a turn belongs to: the first version of its subject. */
    int group(long sequence) {
        for (var i = spans.size() - 1; i >= 0; i--) {
            if (sequence >= spans.get(i).from()) {
                return spans.get(i).group();
            }
        }
        return spans.getFirst().group();
    }

    /** The session's opening subject: its stated purpose, else its business objective; null when neither. */
    static String openingSubject(AgentSession session) {
        if (session.getPurpose() != null && !session.getPurpose().isBlank()) {
            return session.getPurpose().strip();
        }
        var context = session.getContext();
        return context != null && context.get("business_objective") instanceof String objective
                && !objective.isBlank() ? objective.strip() : null;
    }

    /** Whether two subjects name the same topic: telling words shared, at least half the shorter one's. */
    static boolean sameSubject(String a, String b) {
        var ta = telling(a);
        var tb = telling(b);
        if (ta.isEmpty() || tb.isEmpty()) {
            return false;
        }
        var shared = new HashSet<>(ta);
        shared.retainAll(tb);
        return !shared.isEmpty() && shared.size() * 2 >= Math.min(ta.size(), tb.size());
    }

    /** A subject's words of three letters or more, an Arabic article or joined letter taken off. */
    private static Set<String> telling(String subject) {
        var out = new HashSet<String>();
        for (var w : Phrases.normalise(subject == null ? "" : subject).split(" ")) {
            var stem = w;
            for (var prefix : List.of("وال", "بال", "فال", "لل", "ال")) {
                if (stem.startsWith(prefix) && stem.length() - prefix.length() >= 3) {
                    stem = stem.substring(prefix.length());
                    break;
                }
            }
            if (stem.length() >= 3 && !COMMON.contains(stem)) {
                out.add(stem);
            }
        }
        return out;
    }
}
