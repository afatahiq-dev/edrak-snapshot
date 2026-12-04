package com.isc.edrak.console;

/**
 * The enterprise could not answer, and asking again now would only repeat it.
 *
 * <p>Distinct from a declined answer. A decline is a fact about one sentence —
 * halving the batch isolates it and the rest still renders. An unavailable
 * endpoint is a fact about the endpoint, and every further call in the same
 * render is a call into an outage. Labeeb's team counted twenty-eight of them
 * in a minute on 27 September.
 */
public class ModelUnavailableException extends RuntimeException {

    public ModelUnavailableException(String message) {
        super(message);
    }
}
