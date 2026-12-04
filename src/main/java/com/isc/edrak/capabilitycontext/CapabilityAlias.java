package com.isc.edrak.capabilitycontext;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * What another system calls a capability ISC holds.
 *
 * <p>Architecture's ruling of 25 September: ISC owns a stable, opaque
 * canonical identity — {@code CAP-00000001}, issued here and never reused —
 * and everything a partner calls the same capability is an alias around it.
 *
 * <p>The ruling was not theoretical. Labeeb announced the same GINI tool as
 * {@code gini.gini_create_checkout_quote} and later, after renaming its
 * systems, as {@code gini_commerce_an.gini_create_checkout_quote}. Because the
 * external id was treated as the identity, ISC filed one capability twice and
 * believed it held sixty-five where it held sixty-three. An alias is how a
 * partner's convention stops being ISC's identity.
 */
@Entity
@Table(name = "capability_alias")
public class CapabilityAlias {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "capability_id", nullable = false, updatable = false)
    private UUID capabilityId;

    @Column(name = "alias", nullable = false, length = 160, updatable = false)
    private String alias;

    @Column(name = "announced_by", nullable = false, length = 160)
    private String announcedBy;

    @Column(name = "endpoint_name", length = 160)
    private String endpointName;

    @Column(name = "provider", length = 256)
    private String provider;

    @Column(name = "first_seen_at", nullable = false, updatable = false)
    private Instant firstSeenAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    protected CapabilityAlias() {
    }

    public CapabilityAlias(UUID capabilityId, String alias, String announcedBy, String endpointName,
                           String provider, Instant at) {
        this.id = UUID.randomUUID();
        this.capabilityId = capabilityId;
        this.alias = alias;
        this.announcedBy = announcedBy;
        this.endpointName = endpointName;
        this.provider = provider;
        this.firstSeenAt = at;
        this.lastSeenAt = at;
    }

    /** Seen again, possibly from a different endpoint than the one that first said it. */
    public void seen(String announcedBy, String endpointName, String provider, Instant at) {
        this.announcedBy = announcedBy == null || announcedBy.isBlank() ? this.announcedBy : announcedBy;
        this.endpointName = endpointName == null || endpointName.isBlank() ? this.endpointName : endpointName;
        this.provider = provider == null || provider.isBlank() ? this.provider : provider;
        this.lastSeenAt = at;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCapabilityId() {
        return capabilityId;
    }

    public String getAlias() {
        return alias;
    }

    public String getAnnouncedBy() {
        return announcedBy;
    }

    public String getEndpointName() {
        return endpointName;
    }

    public String getProvider() {
        return provider;
    }

    public Instant getFirstSeenAt() {
        return firstSeenAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }
}
