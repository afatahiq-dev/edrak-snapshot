package com.isc.edrak.challenge;

/**
 * No challenge assessment by that reference, or none the caller may read. The two are answered alike (404) so a
 * refusal does not confirm that a classified assessment exists.
 */
public class ChallengeAssessmentNotFoundException extends RuntimeException {

    public ChallengeAssessmentNotFoundException(String reference) {
        super("No challenge assessment for reference '%s'.".formatted(reference));
    }
}
