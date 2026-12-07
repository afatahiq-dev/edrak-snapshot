package com.isc.edrak.helixfeedback;

import com.isc.edrak.enrichment.EnrichmentProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Mining checklist C-10: Helix is one outside service, so it has one ceiling. Feedback to Helix
 * ({@code edrak.helix.feedback.ceiling}) is set apart from what is asked of it ({@code edrak.enrichment.ceiling}), and
 * could be raised above it: confirmed CONFIDENTIAL text would then reach Helix while every ask held it back. Refused at
 * startup; a feedback ceiling at or below the enrichment ceiling starts as before.
 */
@Component
public class HelixCeilings {

    public HelixCeilings(ObjectProvider<HelixFeedbackProperties> feedback, ObjectProvider<EnrichmentProperties> asks) {
        var f = feedback.getIfAvailable();
        var a = asks.getIfAvailable();
        if (f != null && a != null) {
            requireWithin(f, a);
        }
    }

    public static void requireWithin(HelixFeedbackProperties feedback, EnrichmentProperties asks) {
        if (feedback.ceiling() != asks.ceiling() && feedback.ceiling().isAtLeastAsSensitiveAs(asks.ceiling())) {
            throw new IllegalStateException("edrak.helix.feedback.ceiling (" + feedback.ceiling() + ") is above "
                    + "edrak.enrichment.ceiling (" + asks.ceiling() + "). Helix is one outside service with one "
                    + "ceiling: set the feedback ceiling at or below it (mining checklist C-10).");
        }
    }
}
