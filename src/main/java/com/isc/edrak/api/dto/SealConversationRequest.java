package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;

/**
 * A finished conversation to seal as a source (ADR-036).
 *
 * @param transcript the whole transcript, base64 — the bytes that get hashed
 *                   and stored; statements are located inside them by sequence
 * @param statements the human utterances, verbatim and in order; never the
 *                   agent's turns, never an interpretation (amendment 2)
 */
public record SealConversationRequest(
        @NotBlank String sessionId,
        @NotBlank String transcript,
        @NotEmpty List<@Valid Statement> statements,
        // Required, and these are the two fields in this record that decide what
        // the seal reaches. The window is the ONLY thing separating one
        // conversation's citations from another's: object_source_ref carries no
        // session key, so resolveQuotes selects on created_by and then filters
        // by time. With both bounds null there is no filter, and a single seal
        // reaches every pending quote that identity has ever made.
        //
        // That was destructive while the quotes this transcript did not contain
        // were condemned for good — one request with two fields omitted would
        // have judged an agent's entire backlog, permanently and silently. A
        // seal binds and does not judge now, so the loss is gone; the reach is
        // not. Every quote this transcript happens to contain would be bound to
        // it, and containment is not an identifying function, so provenance
        // would be attached to a conversation it did not come from — which
        // reads as verified and passes the confirm gate in silence. Both bounds
        // stay required, and the service refuses their absence a second time.
        @NotNull Instant startedAt,
        @NotNull Instant closedAt,
        @NotBlank String agentIdentity,
        @NotEmpty List<String> participantFunctions,
        @NotBlank String protocolVersion,
        @NotNull Classification classification,
        String sourceDepartment) {

    /**
     * @param speakerPrincipalRef the accountable reference for the speaker,
     *                            kept in the restricted plane; optional
     */
    public record Statement(
            int sequence,
            @NotBlank String text,
            @NotBlank String speakerFunction,
            String speakerPrincipalRef,
            Instant spokenAt) {
    }
}
