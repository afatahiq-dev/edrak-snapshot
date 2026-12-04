package com.isc.edrak.directed;

import com.isc.edrak.constitution.OperatingConstitution;
import com.isc.edrak.objective.InteractionObjective;
import com.isc.edrak.security.CallerIdentity;

/**
 * The gate a directed session's open passes (BAIP-001 §11 step 4, §16, §17;
 * ADR-058). The directed session owns the port; the certification register
 * implements it, so the core never names the register.
 *
 * <p>An agent drives directed sessions only when it holds a signed, unrevoked
 * certification ({@code CRT-}) for the current BAIP version, whose Operating
 * Constitution major version is the one the session pins (EOC-001 art. 15). A
 * certification run's own session is admitted without one: it is how an agent
 * becomes certified. With {@code EDRAK_DIRECTED_REQUIRE_CERTIFICATION=false}
 * an uncertified agent is admitted, and the session says {@code certified: false}.
 */
public interface CertificationGate {

    /**
     * How a session was admitted.
     *
     * @param admission        {@link DirectedSession.Admission}: CERTIFIED, GATE_OFF or CERTIFICATION_RUN
     * @param certificationRef the CRT- that admitted it, or the run it belongs to; null with the gate off and none held
     */
    record Admission(String admission, String certificationRef) {
    }

    /**
     * Admits the open, or throws {@link com.isc.edrak.governance.RefusedException} {@code AGENT_NOT_CERTIFIED}
     * with its reason and remedy.
     *
     * @param required whether a certification is required (EDRAK_DIRECTED_REQUIRE_CERTIFICATION)
     */
    Admission admit(CallerIdentity caller, String agentVersion, InteractionObjective objective,
                    OperatingConstitution.Snapshot eoc, boolean required);
}
