package com.isc.edrak.session.topic;

/**
 * A conversation moved to another topic (ADR-079). Published by {@link ConversationTopics} <strong>after</strong> the
 * transaction that recorded the shift has committed (the {@code conversation_topic} row, the
 * {@code CONVERSATION_TOPIC} session event and the audit record), so a listener that reads the database sees the new
 * topic, and {@link ConversationTopics#current} already answers it.
 *
 * <p>Because it is published outside any transaction, listen with a plain {@code @EventListener}. A
 * {@code @TransactionalEventListener} must set {@code fallbackExecution = true} or it never hears it. Listeners run on
 * the thread that recorded the shift, which may be a sync's: do the work elsewhere (queue it) if it is not cheap. A
 * listener that throws is logged and does not undo the shift.
 *
 * @param sessionPublicId the session, e.g. {@code SES-00000995}
 * @param oldVersion      the topic version before (1 when it was the opening topic)
 * @param newVersion      the new topic version, always {@code oldVersion + 1}
 * @param subject         the new subject, as {@link Topic#subject()}
 * @param since           the turn sequence where the new topic began, as {@link Topic#since()}
 */
public record ConversationTopicShifted(String sessionPublicId, int oldVersion, int newVersion, String subject,
                                       long since) {
}
