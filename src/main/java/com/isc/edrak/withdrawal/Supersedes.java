package com.isc.edrak.withdrawal;

import com.isc.edrak.governance.RefusedException;
import org.springframework.ai.mcp.annotation.McpToolParam;

import java.util.List;

/**
 * A correction in one step (ADR-081, decision 2): the optional
 * {@code supersedes} of {@code edrak.propose_service},
 * {@code edrak.propose_transaction_pattern}, {@code edrak.propose_solution},
 * {@code edrak.propose_pain} and {@code edrak.propose_experience}. The pending
 * version named is withdrawn on the person's words, by the rules of
 * {@code edrak.withdraw_proposal}, and the new wording is proposed in the same
 * transaction: both happen or neither does.
 *
 * @param version      the pending version the person corrected
 * @param sourceQuotes the person's words taking it back, verbatim, from turns of this session synced after it
 * @param ref          the object it belongs to; needed by {@code edrak.propose_pain}, whose new statement is not
 *                     matched to a pain by name, and otherwise only checked against the object the proposal names
 */
public record Supersedes(
        @McpToolParam(description = "The pending version the person corrected.") Long version,
        @McpToolParam(description = "The person's words taking it back, verbatim, from turns of this session synced "
                + "after it.") List<String> sourceQuotes,
        @McpToolParam(description = "The object it belongs to; required on edrak.propose_pain (PAIN-…), otherwise "
                + "only checked against the object the proposal names.", required = false) String ref) {

    public Supersedes {
        sourceQuotes = sourceQuotes == null ? List.of() : List.copyOf(sourceQuotes);
    }

    public Supersedes(Long version, List<String> sourceQuotes) {
        this(version, sourceQuotes, null);
    }

    /** The reason a supersession writes on the version it withdraws. */
    public static String reason(long replacedBy) {
        return "The person corrected it; superseded by version " + replacedBy + ".";
    }

    /**
     * The version it names, once it is known to belong to {@code ref}: the
     * object the proposal resolved to. Refused {@code SUPERSEDES_NOT_PENDING}
     * when no version is named, or another object is.
     */
    public long requireFor(String ref) {
        if (version == null || version < 1) {
            throw new RefusedException("SUPERSEDES_NOT_PENDING", 422, "supersedes names the pending version the "
                    + "person corrected: {version, sourceQuotes}.", "Send supersedes.version.", "supersedes.version");
        }
        if (this.ref != null && !this.ref.isBlank() && !ProposalKind.normalise(this.ref).equals(ref)) {
            throw notPending(ref, version, "this proposal is " + ref + ", not " + this.ref.strip()
                    + " (its name resolves to the object it is)");
        }
        return version;
    }

    /**
     * Refused before anything is written: the version to supersede is not a
     * pending version of the object this proposal is.
     */
    public static RefusedException notPending(String ref, Long version, String why) {
        return new RefusedException("SUPERSEDES_NOT_PENDING", 409, "Nothing was superseded or proposed: " + why
                + ".", "Supersede the pending version of the same object (the same name in the same domain); when "
                + "the person's correction changes the name, withdraw the old proposal with edrak.withdraw_proposal "
                + "and propose the new one without supersedes. Nothing was recorded.", "supersedes");
    }
}
