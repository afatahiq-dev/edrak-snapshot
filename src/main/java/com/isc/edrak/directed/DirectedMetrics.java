package com.isc.edrak.directed;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * The directed session's series of BAIP-001 §18. The directive latency,
 * fallback, HOLD and proposal series are the composer's and its timers'
 * (ADR-056).
 *
 * <table>
 *   <tr><td>{@code edrak.directed.guard{check,verdict}}</td><td>every check on every turn</td></tr>
 *   <tr><td>{@code edrak.directed.guard.latency}</td><td>one verdict, start to finish (§9.4: 300 ms)</td></tr>
 *   <tr><td>{@code edrak.directed.guard.late}</td><td>verdicts over the budget</td></tr>
 *   <tr><td>{@code edrak.directed.adherence.breach{agent}}</td><td>agent turns that broke their directive</td></tr>
 *   <tr><td>{@code edrak.directed.objective.met}</td><td>objectives met at close</td></tr>
 *   <tr><td>{@code edrak.directed.sessions{state}}</td><td>sessions by directed state, from the record</td></tr>
 *   <tr><td>{@code edrak.directed.guard.unavailable}</td><td>turns the guard could not judge: the session paused (§15)</td></tr>
 *   <tr><td>{@code edrak.directed.adherence.suspended{agent}}</td><td>suspensions of an agent's right to drive (EOC-001 art. 14 (4))</td></tr>
 *   <tr><td>{@code edrak.directed.suggestion{outcome}}</td><td>outside suggestions landed in a pool, put to the expert, and the expert's answer (ADR-057)</td></tr>
 *   <tr><td>{@code edrak.directed.admission{admission}}</td><td>sessions opened, by how the certification gate admitted them (ADR-058)</td></tr>
 *   <tr><td>{@code edrak.directed.refused{code}}</td><td>opens refused, by code: AGENT_NOT_CERTIFIED among them (ADR-058)</td></tr>
 * </table>
 *
 * <p>The directive latency and the guard latency publish histogram buckets,
 * so the alert on a directive p95 over 6 s (ADR-058) reads them with
 * {@code histogram_quantile}.
 */
@Component
public class DirectedMetrics {

    private final MeterRegistry meters;
    private final Timer guardLatency;
    private final Counter guardLate;
    private final Counter objectiveMet;
    private final Counter guardUnavailable;

    public DirectedMetrics(MeterRegistry meters, DirectedSessionRepository sessions) {
        this.meters = meters;
        this.guardLatency = Timer.builder("edrak.directed.guard.latency").publishPercentileHistogram()
                .description("The deterministic guard's verdict on one turn (BAIP-001 §9.4)").register(meters);
        this.guardUnavailable = Counter.builder("edrak.directed.guard.unavailable")
                .description("Turns the guard could not judge; the session paused (BAIP-001 §15)").register(meters);
        this.guardLate = Counter.builder("edrak.directed.guard.late")
                .description("Guard verdicts over their budget").register(meters);
        this.objectiveMet = Counter.builder("edrak.directed.objective.met")
                .description("Interaction objectives met at a directed session's close").register(meters);
        for (var state : DirectedState.values()) {
            Gauge.builder("edrak.directed.sessions", sessions, r -> r.countByState(state))
                    .tag("state", state.name()).description("Directed sessions by state (BAIP-001 §18)").register(meters);
        }
    }

    void guard(String check, String verdict) {
        Counter.builder("edrak.directed.guard").tag("check", check).tag("verdict", verdict)
                .description("Objective guard verdicts (BAIP-001 §8)").register(meters).increment();
    }

    void guardTook(Duration took, Duration budget) {
        guardLatency.record(took);
        if (took.compareTo(budget) > 0) {
            guardLate.increment();
        }
    }

    void breach(String agent) {
        Counter.builder("edrak.directed.adherence.breach").tag("agent", agent)
                .description("Agent turns that broke their directive (EOC-001 art. 14)").register(meters).increment();
    }

    void objectiveMet() {
        objectiveMet.increment();
    }

    /**
     * §18 {@code edrak.directed.directive.latency{phase,outcome}}: from the
     * expert's final utterance received to the first byte of a directive (a
     * delta, a HOLD or the directive) and to the directive complete.
     */
    void directiveLatency(String phase, String outcome, Duration took) {
        Timer.builder("edrak.directed.directive.latency").tag("phase", phase).tag("outcome", outcome)
                .publishPercentileHistogram()
                .description("A directive's latency after the expert's final utterance (BAIP-001 §9.4)")
                .register(meters).record(took);
    }

    /** §18 {@code edrak.directed.fallback{reason}}: a composed directive replaced by the deterministic one. */
    void fallback(String reason) {
        Counter.builder("edrak.directed.fallback").tag("reason", reason)
                .description("Composed directives replaced by the deterministic fallback (ADR-056)").register(meters).increment();
    }

    /** {@code edrak.directed.hold}: HOLDs sent at the first-byte budget (D-5). */
    void hold() {
        Counter.builder("edrak.directed.hold").description("HOLD directives sent at the first-byte budget (D-5)")
                .register(meters).increment();
    }

    /** {@code edrak.directed.proposal{outcome}}: proposals EdrakQi made on the record after an OFFER_TO_RECORD (§12.2). */
    void proposal(String outcome) {
        Counter.builder("edrak.directed.proposal").tag("outcome", outcome)
                .description("Proposals on the record after the expert agreed (BAIP-001 §12.2)").register(meters).increment();
    }

    /** §15: the guard could not judge a turn; there is no unguarded driving, so the session paused. */
    void guardUnavailable() {
        guardUnavailable.increment();
    }

    /** EOC-001 art. 14 (4): an agent's right to drive was suspended. */
    void suspended(String agent) {
        Counter.builder("edrak.directed.adherence.suspended").tag("agent", agent)
                .description("Suspensions of an agent's right to drive directed sessions (EOC-001 art. 14)")
                .register(meters).increment();
    }

    /** ADR-057: LANDED in a pool; then the expert's answer to one put to them, YES, NO or UNCLEAR. */
    void suggestion(String outcome) {
        Counter.builder("edrak.directed.suggestion").tag("outcome", outcome)
                .description("Outside suggestions in directed sessions (BAIP-001 §13)").register(meters).increment();
    }

    /** ADR-058: a session opened, by how the certification gate admitted it. */
    void admitted(String admission) {
        Counter.builder("edrak.directed.admission").tag("admission", admission)
                .description("Directed sessions opened, by admission (ADR-058)").register(meters).increment();
    }

    /** An open refused, by its code (AGENT_NOT_CERTIFIED among them). */
    void refused(String code) {
        Counter.builder("edrak.directed.refused").tag("code", code)
                .description("Directed sessions refused at open, by code (BAIP-001 §16)").register(meters).increment();
    }
}
