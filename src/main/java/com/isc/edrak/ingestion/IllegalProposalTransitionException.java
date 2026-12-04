package com.isc.edrak.ingestion;

/** Raised when a proposal decision is not permitted from its current state. */
public class IllegalProposalTransitionException extends RuntimeException {

    public IllegalProposalTransitionException(String publicId, ProposalState from,
                                              ProposalState to) {
        super("Proposal %s cannot move from %s to %s.".formatted(publicId, from, to));
    }
}
