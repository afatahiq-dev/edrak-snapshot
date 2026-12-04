package com.isc.edrak.enrichment;

/**
 * An agent outside ISC that EdrakQi may ask about experiences elsewhere: the
 * port the enrichment service calls, so the one implementation that speaks
 * Helix's wire ({@link HelixAdvisorClient}) can be replaced by a fake in tests
 * and by another advisor later without the service changing.
 *
 * <p>An advisor answers in words. It never writes to the record: what it says
 * is read by {@link EnrichmentAnswerReader} as data and proposed, by a person's
 * request, as suggestions a person still has to adopt.
 */
public interface ExternalAdvisor {

    /** The advisor's name as a person sees it, e.g. {@code Helix}. */
    String name();

    /** Which of its doors EdrakQi uses, for the record, e.g. {@code founder-studio/stream}. */
    String channel();

    /** Whether it can be asked from this instance, and if not, what is missing — never a secret. */
    Readiness readiness();

    /**
     * Asks one question in a conversation of its own: nothing said for another
     * request is in its context.
     *
     * @param title   how the advisor should name the conversation, e.g. the {@code ENR-} id
     * @param message the whole question
     */
    AdvisorAnswer ask(String title, String message);

    /**
     * Asks in a conversation already opened for the same subject (ADR-053 amendment 4), so what was said there —
     * the advisor's earlier suggestions and EdrakQi's feedback on them — is in its context. A null {@code threadId}
     * is {@link #ask(String, String)}. An advisor that keeps no conversations answers in a new one, which is what
     * this default does; the answer's {@code threadId} says which conversation it was.
     *
     * @param threadId the advisor's conversation to continue, or null for a new one
     */
    default AdvisorAnswer ask(String threadId, String title, String message) {
        return ask(title, message);
    }

    record Readiness(boolean configured, String reason) {
    }

    /**
     * What came back. {@code answered} with the text as written (capped), or
     * not, with a plain {@code failure} naming the cause. {@code threadId} is
     * the advisor's own conversation, when one was opened.
     */
    record AdvisorAnswer(boolean answered, String text, String failure, String threadId) {

        public static AdvisorAnswer answered(String text, String threadId) {
            return new AdvisorAnswer(true, text, null, threadId);
        }

        public static AdvisorAnswer failed(String failure, String threadId) {
            return new AdvisorAnswer(false, null, failure, threadId);
        }
    }
}
