package com.isc.edrak.component;

/**
 * Where a component or a composition was proposed from (V079).
 *
 * <p>One origin today. A component is proposed on the record of a directed
 * session, by EdrakQi under the business agent's identity, after the expert
 * agreed to record something said in it (BAIP-001 §12.2); {@code originRef} is
 * that session. Widening this is a migration and a decision, not a code path.
 */
public enum ComponentOrigin {
    DIRECTED_SESSION
}
