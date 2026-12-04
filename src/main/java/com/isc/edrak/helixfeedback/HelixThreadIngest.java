package com.isc.edrak.helixfeedback;

import com.isc.edrak.enrichment.AskedFor;
import com.isc.edrak.enrichment.ExternalAdvisor;
import com.isc.edrak.enrichment.HelixThreads;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Feedback goes to Helix as a message in the thread of the subject it is about (ADR-053 amendment 4; owner,
 * 20 October 2026): Helix offers no tool that takes knowledge in, but it keeps what is said in a thread, and EdrakQi
 * keeps one thread per experience and pain ({@link HelixThreads}). So a confirmation, or what people did with
 * Helix's suggestions, lands where Helix will next be asked about the same subject.
 *
 * <p>The subject: an experience's own; a pain's own; a transaction pattern's first experience, else nothing; a
 * suggestion's or a request's, the experience or pain its {@code ENR-} request was about. With no subject the item
 * is sent in a thread of its own, which Helix reads and forgets — still sent, so the queue drains.
 *
 * <p>The message is the payload exactly as queued, under a short note that it is feedback and needs no answer
 * beyond an acknowledgement. Helix's reply is on the wire and nowhere else: nothing it says to feedback is proposed.
 * The exchange goes through the advisor, so the wire hears it (ADR-073) named {@value #WIRE_KIND}.
 */
@Component
public class HelixThreadIngest implements HelixIngest {

    static final String WIRE_KIND = "FEEDBACK";

    static final String PREFACE = """
            [Feedback from EdrakQi — no suggestions are asked for. It tells you what people at ISC confirmed, rejected \
            or affirmed, so your next answers about this subject build on it. Reply with one short line acknowledging \
            it.]

            """;

    private final ExternalAdvisor advisor;
    private final HelixThreads threads;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public HelixThreadIngest(ExternalAdvisor advisor, HelixThreads threads, JdbcTemplate jdbc, ObjectMapper json) {
        this.advisor = advisor;
        this.threads = threads;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public boolean available() {
        return advisor.readiness().configured();
    }

    @Override
    public String name() {
        return threads.stateful() ? "helix/thread" : "helix/new-thread";
    }

    @Override
    public void send(HelixFeedbackStore.Row item) {
        var subject = subjectOf(item);
        var message = PREFACE + json.writeValueAsString(item.payload());
        var answer = AskedFor.in(new AskedFor.About(enrichmentOf(item), WIRE_KIND, HelixFeedbackQueue.system()),
                () -> threads.ask(advisor, subject, "EdrakQi feedback " + item.publicId(), message));
        if (!answer.answered()) {
            throw new IllegalStateException(answer.failure());
        }
    }

    /** The experience or pain whose thread the item belongs in; null when it belongs to none. */
    String subjectOf(HelixFeedbackStore.Row item) {
        return switch (item.kind()) {
            case CONFIRMED_EXPERIENCE, CONFIRMED_PAIN -> item.subjectRef();
            case CONFIRMED_TRANSACTION_PATTERN -> first(jdbc.queryForList("""
                    SELECT v.experience_refs[1] FROM transaction_pattern p
                    JOIN transaction_pattern_version v ON v.pattern_id = p.id
                    WHERE p.public_id = ? AND v.version = ?
                    """, String.class, item.subjectRef(), item.subjectVersion()));
            case SUGGESTION_OUTCOME, HELIX_PROPOSALS_DECIDED -> aboutOf(enrichmentOf(item));
            // ADR-089: told in the thread of the experience that relieved (or did not relieve) the pain.
            case EXPERIENCE_OUTCOME -> item.payload().get("experience") instanceof String ref ? ref : null;
        };
    }

    /** The ENR- an item is about, when it is about one. */
    private static String enrichmentOf(HelixFeedbackStore.Row item) {
        return switch (item.kind()) {
            case HELIX_PROPOSALS_DECIDED -> item.subjectRef();
            case SUGGESTION_OUTCOME -> item.payload().get("enrichment") instanceof String ref ? ref : null;
            default -> null;
        };
    }

    /** What an ENR- request was about: its experience, or the pain it weighed. */
    private String aboutOf(String enrichmentRef) {
        if (enrichmentRef == null) {
            return null;
        }
        return first(jdbc.queryForList("""
                SELECT coalesce(e.public_id, r.input ->> 'painRef')
                FROM enrichment_request r LEFT JOIN experience e ON e.id = r.experience_id
                WHERE r.public_id = ?
                """, String.class, enrichmentRef));
    }

    private static String first(java.util.List<String> found) {
        return found.isEmpty() ? null : found.getFirst();
    }
}
