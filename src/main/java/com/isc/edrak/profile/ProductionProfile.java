package com.isc.edrak.profile;

/**
 * The named production profiles of ARP-001 v1.2 §0.1 (Architect Team ruling
 * R6, 15 September 2026). EdrakQi is deployed in one of three fixed sets of
 * faculties, or in no profile at all (development, unconstrained).
 *
 * <p>A profile is a promise the deployment makes to every agent that
 * connects: what may be ingested here, whether a semantic intervention can
 * ever arrive, whether capability negotiation exists. {@link
 * ProductionProfileGuard} refuses a configuration that would break the
 * promise; {@link ProductionProfileService} reports what is actually wired.
 */
public enum ProductionProfile {

    /** No profile declared: every faculty follows its own configuration. Never a production state. */
    DEVELOPMENT,

    /** Conversational institutional cognition: relationships, governed memory, conversational acquisition, deterministic interventions, the Constitution. No document ingestion, no semantic interventions, no capability negotiation. */
    P1_CONVERSATIONAL_INSTITUTIONAL_COGNITION,

    /** P1 plus document ingestion through a candidate selected after C1, and semantic interventions under the cryptographic gate (§6.3). */
    P2_SEMANTIC_INSTITUTIONAL_COGNITION,

    /** P2 plus capability-agent relationships, discovery, negotiation and experience composition (Phase 3). Not yet implementable. */
    P3_EXPERIENCE_FACTORY_COGNITION;

    public static ProductionProfile parse(String value) {
        if (value == null || value.isBlank()) {
            return DEVELOPMENT;
        }
        var v = value.strip().toUpperCase();
        for (var p : values()) {
            if (p.name().equals(v) || p.name().startsWith(v + "_")) {
                return p;
            }
        }
        throw new IllegalArgumentException("Unknown production profile '" + value + "'. Known: DEVELOPMENT, P1, P2, P3 "
                + "(ARP-001 v1.2 §0.1).");
    }

    public boolean isProduction() {
        return this != DEVELOPMENT;
    }

    public String shortName() {
        return this == DEVELOPMENT ? "DEVELOPMENT" : name().substring(0, 2);
    }
}
