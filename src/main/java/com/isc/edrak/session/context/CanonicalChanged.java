package com.isc.edrak.session.context;

import com.isc.edrak.outbox.EventType;

import java.util.UUID;

/**
 * A governed change that has been published from the outbox — the single
 * fact every projection and every live session learns about the same way.
 * Raised after the outbox handler's transaction commits.
 */
public record CanonicalChanged(EventType eventType, String aggregateType, UUID aggregateId,
                               String aggregatePublicId, Long aggregateVersion,
                               String originSessionPublicId) {

    /**
     * A change whose originating conversation is not known — a projection
     * rebuild, a scheduled transition, an act performed outside any session.
     * Such a change reaches the governance surfaces and no conversation
     * (ruling R-C, 2026-10-01).
     */
    public CanonicalChanged(EventType eventType, String aggregateType, UUID aggregateId,
                            String aggregatePublicId, Long aggregateVersion) {
        this(eventType, aggregateType, aggregateId, aggregatePublicId, aggregateVersion, null);
    }

    public boolean hasOriginSession() {
        return originSessionPublicId != null && !originSessionPublicId.isBlank();
    }
}
