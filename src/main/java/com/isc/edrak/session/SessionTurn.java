package com.isc.edrak.session;

import java.time.Instant;

/**
 * One material conversation turn the agent makes available (§5.4).
 *
 * @param turnRef             the agent's own id for the turn; a retried sync with the same ref is ignored
 * @param role                who spoke; only HUMAN turns become citable statements at seal
 * @param speakerFunction     the function the human spoke for — never a name
 * @param speakerPrincipalRef the restricted accountability reference; kept, never returned as provenance
 */
public record SessionTurn(String turnRef, TurnRole role, String speakerFunction,
                          String speakerPrincipalRef, String text, Instant spokenAt,
                          String composedBy, String saidSha256) {

    /**
     * A turn with no fingerprint of a longer reply: every turn but an agent's under ARP-001 v1.2 (ADR-094), where
     * {@code text} is the question the agent put and {@code saidSha256} the sha256 of what it actually said.
     */
    public SessionTurn(String turnRef, TurnRole role, String speakerFunction,
                       String speakerPrincipalRef, String text, Instant spokenAt, String composedBy) {
        this(turnRef, role, speakerFunction, speakerPrincipalRef, text, spokenAt, composedBy, null);
    }

    /**
     * A turn whose words are the speaker's own. The overwhelming majority, and
     * the only kind an agent can sync over the wire.
     */
    public SessionTurn(String turnRef, TurnRole role, String speakerFunction,
                       String speakerPrincipalRef, String text, Instant spokenAt) {
        this(turnRef, role, speakerFunction, speakerPrincipalRef, text, spokenAt, null);
    }
}
