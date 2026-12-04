package com.isc.edrak.activity;

import java.time.Instant;

/**
 * One act, as the audit record holds it: who, what, on which object, whether
 * it was allowed, and when.
 *
 * @param detail the row's {@code detail} as a JSON object, with any key that names a credential redacted
 */
public record ActivityRow(String id, Instant occurredAt, String actor, String actorType, String agentId,
                          String action, String objectType, String objectPublicId, Long objectVersion,
                          String outcome, String correlationId, Object detail) {

    /** The position of this row, for paging past it. */
    public String cursor() {
        return occurredAt + "~" + id;
    }
}
