package com.isc.edrak.helixfeedback;

import com.isc.edrak.common.Classification;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * What EdrakQi would tell Helix, and whether it may (owner, 18 October 2026: "we might update Helix itself with
 * knowledge about certain pains and experiences"). Configuration, not governed text.
 *
 * <p>Queueing is local: a row nobody sends never leaves the boundary, so it is on by default. Sending is data
 * egress, the owner's decision, and off by default; on (owner, 20 October 2026), each item is sent as a message in
 * the Helix thread of the subject it is about ({@link HelixThreadIngest}).
 *
 * @param queueEnabled whether confirmations and suggestion outcomes are queued at all
 *                     ({@code EDRAK_HELIX_FEEDBACK_QUEUE_ENABLED}, default true)
 * @param sendEnabled  whether QUEUED items may be sent ({@code EDRAK_HELIX_FEEDBACK_SEND_ENABLED}, default false)
 * @param ceiling      the most sensitive classification that is ever queued or sent
 *                     ({@code EDRAK_HELIX_FEEDBACK_CEILING}, default INTERNAL, as the enrichment ceiling)
 * @param maxPerHour   items sent per rolling hour across the instance ({@code EDRAK_HELIX_FEEDBACK_MAX_PER_HOUR},
 *                     default 20)
 */
@ConfigurationProperties(prefix = "edrak.helix.feedback")
public record HelixFeedbackProperties(Boolean queueEnabled, Boolean sendEnabled, Classification ceiling,
                                      Integer maxPerHour) {

    public HelixFeedbackProperties {
        queueEnabled = queueEnabled == null || queueEnabled;
        sendEnabled = sendEnabled != null && sendEnabled;
        ceiling = ceiling == null ? Classification.INTERNAL : ceiling;
        maxPerHour = maxPerHour == null ? 20 : Math.max(0, maxPerHour);
    }

    /** The defaults: queue on, send off, INTERNAL, 20 an hour. */
    public static HelixFeedbackProperties defaults() {
        return new HelixFeedbackProperties(null, null, null, null);
    }

    /** Whether something of this classification may be told to Helix. Unclassified is refused. */
    public boolean admits(Classification classification) {
        return classification != null && ceiling.isAtLeastAsSensitiveAs(classification);
    }
}
