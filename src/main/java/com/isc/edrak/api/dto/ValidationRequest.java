package com.isc.edrak.api.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Section 6.1: every validation decision carries a reason.
 *
 * <p>{@code acceptUnresolvedEvidence} is the citation gate's second press. A
 * claim citing words that no sealed statement contains is refused on the first
 * attempt, with the quotes named; sending it again with this set says the
 * validator read that and is signing anyway. It is recorded against their name,
 * because an unchecked quote becoming the enterprise's answer should be a
 * decision somebody took rather than a thing that happened.
 */
public record ValidationRequest(@NotBlank String reason, Boolean acceptUnresolvedEvidence) {

    /** A decision taken without meeting the gate: the ordinary case. */
    public ValidationRequest(String reason) {
        this(reason, null);
    }

    public boolean acceptsUnresolvedEvidence() {
        return Boolean.TRUE.equals(acceptUnresolvedEvidence);
    }
}
