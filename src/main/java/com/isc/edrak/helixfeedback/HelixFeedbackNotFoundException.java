package com.isc.edrak.helixfeedback;

/** No such item of feedback for Helix. */
public class HelixFeedbackNotFoundException extends RuntimeException {

    public HelixFeedbackNotFoundException(String ref) {
        super("No feedback for Helix is queued as " + ref + ".");
    }
}
