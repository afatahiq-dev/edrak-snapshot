package com.isc.edrak.observability;

import java.time.Duration;

/**
 * The initial non-functional targets of specification section 25.
 *
 * <p>Here as constants rather than in a dashboard because they are part of the
 * contract, not part of the monitoring: a target that lives only in a Grafana
 * threshold is one nobody can test against, and section 25 asks for these to be
 * met rather than merely observed.
 *
 * <p>They are explicitly <em>initial</em>. Section 25 closes by saying that
 * "final production SLOs, RTO/RPO and capacity sizing must be established from
 * measured PoC workload and enterprise infrastructure requirements rather than
 * guessed in advance", so these are the floor a build must clear before anyone
 * is asked to sign anything — not the number the enterprise will run to.
 */
public final class NonFunctionalTargets {

    /** Section 25: canonical object read, p95 within the data-centre network. */
    public static final Duration CANONICAL_READ_P95 = Duration.ofMillis(500);

    /**
     * Section 25: hybrid recall, p95 — "excluding unusually slow external model
     * provider". Edrak's embedding adapter is deterministic and local
     * (ADR-006), so nothing here waits on a provider; when a real model is
     * configured, that exclusion starts to matter and this number is measured
     * around it rather than through it.
     */
    public static final Duration HYBRID_RECALL_P95 = Duration.ofSeconds(3);

    /** Section 25: projection lag, normal p95, exposed as a metric. */
    public static final Duration PROJECTION_LAG_P95 = Duration.ofSeconds(10);

    private NonFunctionalTargets() {
    }
}
