package com.isc.edrak.provenance;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;

import java.util.Map;
import java.util.UUID;

/**
 * Confirming over unresolved evidence takes a reason (ADR-036 amendment 2).
 *
 * <p>The citation gate's second press lets a person confirm an object whose
 * quotes no sealed statement holds yet. It was built so that this is "recorded
 * as the deliberate act it is", and the record kept the act but not always why:
 * the knowledge and experience routes required a reason, while the component,
 * solution, service and transaction-pattern routes took the reason as optional
 * and stored a missing one as the four letters {@code "null"}. Architecture's
 * audit of 2 November 2026 counts a confirmation over unresolved evidence as
 * provenance only when the override carries a reason, so an override without
 * one is now refused everywhere the override exists, before anything changes.
 *
 * <p>The confirmation's own reason serves: one sentence says both why the
 * object is right and why the evidence is accepted as it stands. Nothing else
 * is asked for, so no confirm path gains a field.
 */
public final class EvidenceOverride {

    /** The refusal's code, which an agent or the console branches on. */
    public static final String REASON_REQUIRED = "OVERRIDE_REASON_REQUIRED";

    private EvidenceOverride() {
    }

    /**
     * Refuses, with 422, a confirmation that crosses {@code unresolved} quotes
     * without a reason; audited as denied. Does nothing when nothing is crossed.
     *
     * <p>The refusal deliberately does not name the second press's field: the
     * console recognises the citation gate by that word and would offer the same
     * press again, which is not what is missing.
     */
    public static void requireReason(String reason, int unresolved, AuditService audit, CallerIdentity caller,
                                     String action, String objectType, UUID objectId, String ref, Long version) {
        if (unresolved <= 0 || (reason != null && !reason.isBlank())) {
            return;
        }
        audit.recordDenied(caller, action, objectType, objectId, ref, version,
                Map.of("reason", "confirming over unresolved evidence without a reason",
                        "unresolvedQuotes", unresolved));
        throw new RefusedException(REASON_REQUIRED, 422,
                "%s rests on %d quote(s) no sealed statement holds, and confirming over them was asked for without "
                        .formatted(ref, unresolved)
                        + "a reason. Confirming over unresolved evidence is recorded with the reason it was "
                        + "accepted, or not at all.",
                "Confirm again with a reason that says why the evidence stands as it is.", "reason");
    }
}
