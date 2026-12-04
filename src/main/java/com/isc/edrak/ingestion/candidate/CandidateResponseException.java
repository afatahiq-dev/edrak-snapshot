package com.isc.edrak.ingestion.candidate;

/**
 * The candidate answered, and the answer was not what the contract asks for:
 * not a JSON document of the agreed shape, cut short at the output ceiling,
 * a refusal, or — for a remote candidate — a declared version other than the
 * one pinned for the run.
 *
 * <p>Thrown rather than returned as "no candidates" because silence would
 * score as omission and hide the real event. A candidate that cannot keep the
 * contract on a document has failed that document, visibly, on the job.
 */
public class CandidateResponseException extends RuntimeException {

    public CandidateResponseException(String message) {
        super(message);
    }

    public CandidateResponseException(String message, Throwable cause) {
        super(message, cause);
    }
}
