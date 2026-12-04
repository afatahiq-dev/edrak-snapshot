package com.isc.edrak.certification;

/**
 * A CRT-'s lifecycle (ADR-058).
 *
 * <pre>
 * RUNNING ─(evaluated: every check passed)─▶ AWAITING_SIGNATURE ─(a person signs)─▶ SIGNED ─(a person revokes)─▶ REVOKED
 * RUNNING ─(evaluated: a check failed)─▶ FAILED
 * </pre>
 *
 * Only SIGNED admits the agent to directed sessions. An agent never signs and never revokes.
 */
public enum CertificationState {
    RUNNING,
    FAILED,
    AWAITING_SIGNATURE,
    SIGNED,
    REVOKED
}
