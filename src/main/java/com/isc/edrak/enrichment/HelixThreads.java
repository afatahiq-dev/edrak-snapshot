package com.isc.edrak.enrichment;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * One Helix thread per subject (V115, ADR-053 amendment 4): an experience ({@code EXP-}) or a pain ({@code PAIN-}),
 * never a person, a session or a draft. Every ask and every piece of feedback about the subject goes through
 * {@link #ask}, which continues the subject's live thread when there is one and keeps the thread the answer came in.
 *
 * <p>Asks about one subject are taken one at a time on this instance, so two messages never race into one thread
 * and two threads are never opened for one subject. A thread is retired after
 * {@link HelixThreadProperties#maxMessages()} messages, and when the answer came in another thread (Helix no longer
 * knew the old one); the next ask opens a fresh one.
 *
 * <p>Off ({@link HelixThreadProperties#stateful()} false), or with no subject, every ask is a thread of its own, as
 * before.
 */
@Component
public class HelixThreads {

    private static final Pattern SUBJECT = Pattern.compile("^(EXP|PAIN)-[0-9]{8}$");

    /** What a continued ask is prefaced with, so Helix reads the thread as context and still answers in full. */
    static final String CONTINUING = """
            [EdrakQi continues its conversation with you about %s. What was said earlier in this thread — your \
            suggestions, and EdrakQi's feedback on which of them people confirmed, rejected or affirmed — is context: \
            build on what was confirmed, do not suggest again what people rejected, and answer this request in full, \
            in exactly the format it asks for.]

            """;

    private final HelixThreadProperties properties;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public HelixThreads(HelixThreadProperties properties, JdbcTemplate jdbc, Clock clock) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public boolean stateful() {
        return properties.stateful();
    }

    /** Whether {@code subject} is one a thread is kept for. */
    static boolean keepsAThread(String subject) {
        return subject != null && SUBJECT.matcher(subject).matches();
    }

    /**
     * Asks {@code advisor} about {@code subject}: in the subject's thread when stateful and there is one, else in a
     * new thread that becomes the subject's. Unchanged when off or the subject keeps no thread.
     */
    public ExternalAdvisor.AdvisorAnswer ask(ExternalAdvisor advisor, String subject, String title, String message) {
        if (!properties.stateful() || !keepsAThread(subject)) {
            return advisor.ask(title, message);
        }
        return within(subject, () -> {
            var live = live(subject);
            var answer = advisor.ask(live, title, live == null ? message : CONTINUING.formatted(subject) + message);
            if (answer.threadId() != null) {
                used(subject, live, answer.threadId());
            }
            return answer;
        });
    }

    /** The subject's live thread, or null. */
    public String live(String subject) {
        var found = jdbc.queryForList("SELECT thread_id FROM helix_thread WHERE subject_ref = ? AND retired_at IS NULL",
                String.class, subject);
        return found.isEmpty() ? null : found.getFirst();
    }

    /** One message went into {@code threadId}: counted, and the thread retired when full or replaced. */
    private void used(String subject, String was, String threadId) {
        var now = Timestamp.from(clock.instant());
        if (was != null && !was.equals(threadId)) {
            retire(subject, "Helix no longer knew the thread; the answer came in a new one.", now);
        }
        var updated = jdbc.update("""
                UPDATE helix_thread SET messages = messages + 1, last_used_at = ?
                WHERE subject_ref = ? AND thread_id = ? AND retired_at IS NULL
                """, now, subject, threadId);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO helix_thread (id, subject_ref, thread_id, opened_at, last_used_at, messages)
                    VALUES (?, ?, ?, ?, ?, 1)
                    ON CONFLICT (subject_ref) WHERE retired_at IS NULL DO NOTHING
                    """, UUID.randomUUID(), subject, threadId, now, now);
        }
        jdbc.update("""
                UPDATE helix_thread SET retired_at = ?, retired_reason = ?
                WHERE subject_ref = ? AND retired_at IS NULL AND messages >= ?
                """, now, "Full: " + properties.maxMessages() + " messages.", subject, properties.maxMessages());
    }

    private void retire(String subject, String reason, Timestamp now) {
        jdbc.update("UPDATE helix_thread SET retired_at = ?, retired_reason = ? WHERE subject_ref = ? "
                + "AND retired_at IS NULL", now, reason, subject);
    }

    private <T> T within(String subject, Supplier<T> work) {
        var lock = locks.computeIfAbsent(subject, s -> new ReentrantLock());
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }
}
