package com.isc.edrak.review;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Whether a person's hand-off to the builder is held to EdrakQi's constitutional gate (ADR-068 amendment 1), and how
 * ({@code edrak.handover.gate-mode}, env {@code EDRAK_HANDOVER_GATE_MODE}). The owner has not yet chosen; the default,
 * {@link Mode#WATCH}, changes nothing a person can do and records what would have been refused.
 *
 * <p>A mutable bean rather than a record, so the mode can be read on every hand-off and set in a test without a
 * second application context.
 */
@ConfigurationProperties(prefix = "edrak.handover")
public class HandoverGateProperties {

    public enum Mode {
        /** Hands over as before; what REFUSE would refuse is recorded as {@code HANDOVER_WOULD_REFUSE}. */
        WATCH,
        /**
         * Refuses a hand-off the gate did not pass (409 {@code GATE_NOT_PASSED} / {@code GATE_NOT_RUN}) unless the
         * person writes a reason, which is the override: audited, kept on the build request, reported monthly. Never on
         * a mandatory requirement, never on an assembly bound to another version.
         */
        REQUIRE_REASON,
        /** Refuses a hand-off the gate did not pass; no override. */
        REFUSE
    }

    private Mode gateMode = Mode.WATCH;

    public Mode getGateMode() {
        return gateMode;
    }

    public void setGateMode(Mode gateMode) {
        this.gateMode = gateMode == null ? Mode.WATCH : gateMode;
    }
}
