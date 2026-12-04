package com.isc.edrak.ingestion.candidate;

/**
 * The candidate could not be reached, or answered with an HTTP failure.
 *
 * <p>Distinct from {@link CandidateResponseException} because the two mean
 * different things to a run: a transport failure says nothing about the
 * candidate's comprehension and the ingestion job may retry it; a contract
 * failure is the candidate's own and is scored as such.
 */
public class CandidateCallException extends RuntimeException {

    public CandidateCallException(String message) {
        super(message);
    }

    public CandidateCallException(String message, Throwable cause) {
        super(message, cause);
    }
}
