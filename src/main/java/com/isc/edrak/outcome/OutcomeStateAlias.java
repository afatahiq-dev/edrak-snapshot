package com.isc.edrak.outcome;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Another word for an outcome the register already holds.
 *
 * <p>The same shape as {@code CapabilityAlias}, against the same failure: ISC's
 * capability register grew to 65 entries holding 63 capabilities because a
 * partner renamed its systems and nothing recorded that the two names were one
 * thing. Outcomes will do worse, because nobody issues them at all — they are
 * words two teams typed independently, and {@code identity_verified} against
 * {@code identity_confirmed} is not a spelling difference a machine may settle.
 *
 * <p>So an alias is written when a person says two words name one outcome. The
 * resolver reads aliases; it never writes them.
 */
@Entity
@Table(name = "outcome_state_alias")
public class OutcomeStateAlias {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "outcome_state_id", nullable = false, updatable = false)
    private UUID outcomeStateId;

    @Column(name = "alias", nullable = false, length = 160, updatable = false)
    private String alias;

    @Column(name = "announced_by", nullable = false, length = 160, updatable = false)
    private String announcedBy;

    /** Why the two are the same outcome, in the words of whoever settled it. */
    @Column(name = "reason", updatable = false)
    private String reason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OutcomeStateAlias() {
    }

    OutcomeStateAlias(UUID outcomeStateId, String alias, String announcedBy, String reason,
                      Instant createdAt) {
        this.id = UUID.randomUUID();
        this.outcomeStateId = outcomeStateId;
        this.alias = alias;
        this.announcedBy = announcedBy;
        this.reason = reason;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOutcomeStateId() {
        return outcomeStateId;
    }

    public String getAlias() {
        return alias;
    }

    public String getAnnouncedBy() {
        return announcedBy;
    }

    public String getReason() {
        return reason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
