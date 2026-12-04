package com.isc.edrak.aspectauthority.gate;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Who approves a chosen design before manufacturing completes (ADR-103 G; amendment 1).
 *
 * @param secondPerson whether the choice's decision (DEC-) must be CONFIRMED by a person other than the one
 *                             who chose ({@code EDRAK_GATE_DESIGN_SECOND_APPROVAL}, default false since the owner's
 *                             ruling of 9 November 2026: "no need for other persons from ISC to confirm"). True
 *                             restores ADR-103 as first deployed
 */
@ConfigurationProperties(prefix = "edrak.manufacturing.design-approval")
public record DesignApprovalProperties(Boolean secondPerson) {

    public DesignApprovalProperties {
        secondPerson = Boolean.TRUE.equals(secondPerson);
    }

    /** Whether a second person confirms the choice before completion. */
    public boolean designSecondApproval() {
        return secondPerson;
    }
}
