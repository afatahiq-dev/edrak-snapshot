package com.isc.edrak.aspectauthority.gate;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How EdrakQi's constitutional gate runs (ADR-068). Whether it acts at all is
 * {@link com.isc.edrak.aspectauthority.CapabilityAuthorityProperties}; this is only its rhythm.
 *
 * @param sweepInterval  how often the sweep re-evaluates experiences that are ready to build and not handed over
 *                       ({@code EDRAK_CAPABILITY_AUTHORITY_GATE_SWEEP_INTERVAL}, default PT1H)
 * @param sweepCap       at most this many experiences per sweep, the longest unevaluated first (default 50)
 * @param adviceTimeout  how long the model is waited on before its advice counts as unavailable (default PT60S)
 * @param adviceFreshFor how long the model's advice on unchanged inputs stands before it is asked again
 *                       (default PT24H)
 * @param adviceMaxTokens the output ceiling of one advice (default 1200)
 * @param adviceCeiling  the most sensitive classification that may be sent to the advising model (default INTERNAL).
 *                       The console's model is an external provider; nothing above INTERNAL leaves the boundary until
 *                       Compliance decides it may, as for the managed embedding provider ({@code ProjectionCeiling})
 *                       and enrichment ({@code edrak.enrichment.ceiling}). Above it, the model is not asked: advice is
 *                       UNAVAILABLE and the gate holds
 * @param requireDesign  ADR-102 A: an experience with no chosen design fails the gate ({@code chosen-design}, reason
 *                       NO_DESIGN) instead of being judged in principle only
 *                       ({@code EDRAK_CAPABILITY_AUTHORITY_GATE_REQUIRE_DESIGN}, default false: design alternatives are
 *                       drafted only in the scoped launch's areas, and a verdict with no design never completes
 *                       manufacturing either way)
 */
@ConfigurationProperties(prefix = "edrak.capability-authority.gate")
public record ConstitutionalGateProperties(Duration sweepInterval, Integer sweepCap, Duration adviceTimeout,
                                           Duration adviceFreshFor, Integer adviceMaxTokens,
                                           com.isc.edrak.common.Classification adviceCeiling, Boolean requireDesign) {

    public ConstitutionalGateProperties {
        sweepInterval = sweepInterval == null ? Duration.ofHours(1) : sweepInterval;
        sweepCap = sweepCap == null || sweepCap < 1 ? 50 : sweepCap;
        adviceTimeout = adviceTimeout == null ? Duration.ofSeconds(60) : adviceTimeout;
        adviceFreshFor = adviceFreshFor == null ? Duration.ofHours(24) : adviceFreshFor;
        adviceMaxTokens = adviceMaxTokens == null || adviceMaxTokens < 200 ? 1200 : adviceMaxTokens;
        adviceCeiling = adviceCeiling == null ? com.isc.edrak.common.Classification.INTERNAL : adviceCeiling;
        requireDesign = requireDesign != null && requireDesign;
    }
}
