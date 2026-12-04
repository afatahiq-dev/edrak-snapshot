package com.isc.edrak.source;

import com.isc.edrak.common.Classification;

import java.time.Instant;
import java.util.List;

/**
 * A finished conversation, sealed as a source (ADR-036).
 *
 * @param sessionId            the session's id, e.g. {@code k1:1}; unique among conversations
 * @param transcript           the whole transcript as bytes — hashed, stored, never edited
 * @param statements           the human utterances, in order; the agent's turns are not statements
 * @param agentIdentity        the agent that took part, e.g. {@code k1-interview-1@agents.edrak}
 * @param participantFunctions the functions of the people who spoke, never their names
 * @param protocolVersion      which frozen protocol the session ran under (its hash)
 * @param classification       how sensitive the transcript is
 * @param sourceDepartment     the department the people spoke for
 */
public record SealConversationCommand(
        String sessionId,
        byte[] transcript,
        List<Statement> statements,
        Instant startedAt,
        Instant closedAt,
        String agentIdentity,
        List<String> participantFunctions,
        String protocolVersion,
        Classification classification,
        String sourceDepartment) {

    /**
     * One human utterance. {@code speakerPrincipalRef} is the restricted audit
     * plane — an accountable reference, retained but never returned as
     * institutional provenance.
     *
     * <p>{@code firstHand} is true only when EdrakQi witnessed the person put
     * the words on the record themselves; {@code relayedBy} names the agent
     * that did, when one did. Neither is set for a statement supplied in a
     * seal request's body: that is the sealer's account of who said what, and
     * the statement says nothing it cannot vouch for.
     */
    public record Statement(int sequence, String text, String speakerFunction,
                            String speakerPrincipalRef, Instant spokenAt,
                            boolean firstHand, String relayedBy) {

        /** A statement whose carrier nobody witnessed: neither first-hand nor attributed to an agent. */
        public Statement(int sequence, String text, String speakerFunction,
                         String speakerPrincipalRef, Instant spokenAt) {
            this(sequence, text, speakerFunction, speakerPrincipalRef, spokenAt, false, null);
        }
    }
}
