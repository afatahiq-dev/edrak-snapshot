package com.isc.edrak.session.topic;

import java.time.Instant;

/**
 * What one conversation is about now (ADR-079): the one answer every component reads instead of the session's
 * opening {@code purpose} and {@code context.business_objective}, which never change. Read it through
 * {@link ConversationTopics#current}.
 *
 * <p><strong>Stable contract.</strong> Other components key on it (closeness to experts' pains, the sync's moves,
 * Helix's re-asking):
 *
 * <ul>
 *   <li>{@code version} is 1 for the opening topic and goes up by exactly one at each shift. It changes whenever, and
 *       only when, the subject does: a cache keyed on {@code (sessionPublicId, version)} is right until the next shift.
 *       {@code focusText} also grows as the person speaks within one version; a cache of anything derived from
 *       {@code focusText} keys on the text itself or tolerates it being a few turns behind.</li>
 *   <li>{@code since} is the {@code agent_session_turn.sequence} of the turn where the topic began: the person's turn
 *       that moved it ({@link Reason#PERSON_SAID}) or the agent's question that opened the first answer of the new
 *       topic ({@link Reason#JUDGEMENTS}). 0 for the opening topic. A turn belongs to the current topic when its
 *       sequence is {@code >= since}.</li>
 * </ul>
 *
 * @param subject         a short phrase in the conversation's language: the person's own words after "I want …"
 *                        when they moved it (e.g. «إدارة الفائض»), the session's purpose (else business objective) for
 *                        the opening topic; when the digest's judgements moved it and the person named nothing, the
 *                        digest model's label (English, three to six words). Null only for an opening topic of a
 *                        session that states neither purpose nor objective
 * @param focusText       the problem text for closeness and relevance: the subject, then the person's own words
 *                        since {@code since}, oldest first, at most {@link TopicProperties#focusTurns()} (8) of their
 *                        latest turns within {@link TopicProperties#focusChars()} (1,500) characters. For the opening
 *                        topic, the purpose, business objective and pain hypothesis come first. Lines separated by
 *                        {@code \n}; never null (empty when nothing is known)
 * @param since           the turn sequence where the topic began; 0 for the opening topic
 * @param version         1 for the opening topic, then 2, 3, … one per shift
 * @param shiftedAt       when the conversation moved, the time boundary of the topic (what was raised before it
 *                        belongs to an earlier topic): when the person's turn that moved it was heard
 *                        ({@link Reason#PERSON_SAID}), or when the turn at {@code since} was recorded
 *                        ({@link Reason#JUDGEMENTS}: the question opening the first answer of the new topic, not the
 *                        later moment the digest noticed); null for the opening topic
 * @param reason          why this is the topic
 * @param evidenceTurnRef the agent's {@code turn_ref} of the turn that moved it (the person's turn, or the first
 *                        answer of the new topic); null for the opening topic
 */
public record Topic(String subject, String focusText, long since, int version, Instant shiftedAt, Reason reason,
                    String evidenceTurnRef) {

    /** The version of a conversation's opening topic. */
    public static final int OPENING_VERSION = 1;

    public Topic {
        focusText = focusText == null ? "" : focusText;
    }

    /** Whether this is still the topic the conversation opened on. */
    public boolean opening() {
        return version == OPENING_VERSION;
    }

    /** Why the conversation is about this. */
    public enum Reason {
        /** The topic the session opened on: its purpose, else its business objective. Never stored. */
        OPENING,
        /** The person said so: "not this, I want …", «ما اريد هذا أريد …» ({@link TopicCues#explicitShift}). */
        PERSON_SAID,
        /** The digest's last judgements share a topic the current subject does not ({@link TopicCues#judgedShift}). */
        JUDGEMENTS,
        /**
         * The topic {@link #JUDGEMENTS} moved to, renamed once in the person's own words when the digest's model had
         * named it: the same {@code since} and {@code shiftedAt}, the next version.
         */
        RENAMED,
        /**
         * The person left the topic without naming the next one: new work announced («عندي الم جديد»), the topic
         * turned down or the subject changed ({@link TopicCues#openedUnnamed}). Its subject is the person's
         * announcement until they say what it is; then it is {@link #RENAMED} in their words. Helix is not asked about
         * it while it is unnamed.
         */
        OPENED
    }

    /** Whether the person has left the last topic and not yet said what this one is. */
    public boolean unnamed() {
        return reason == Reason.OPENED;
    }
}
