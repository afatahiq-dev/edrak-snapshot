package com.isc.edrak.governance;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One function's authority over one domain (specification sections 2 and 6.1).
 *
 * <p>What a configuration file could never say, and this does: when the
 * authority began, who granted it, why, and when it lapses. A grant is
 * immutable once made — the fields that describe what was granted are all
 * {@code updatable = false} — and ends by being revoked rather than edited, so
 * a decision taken while it was live stays explicable afterwards.
 *
 * <p>{@code effective_to} is the field that earns this table its place. Real
 * authority is frequently temporary: a secondment, cover for a leave, a
 * delegation for one quarter. Configuration expresses that only as somebody
 * remembering to edit a file on the right day.
 */
@Entity
@Table(name = "authority_assignment")
public class AuthorityAssignment {

    /** The wildcard domain: authority over everything (section 6.1). */
    public static final String WILDCARD = "*";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "function_code", nullable = false, length = 64, updatable = false)
    private String functionCode;

    @Column(name = "domain_code", nullable = false, length = 64, updatable = false)
    private String domainCode;

    /**
     * CONFIRM or SUPPLY. Defaults to CONFIRM so that a grant written without a
     * kind means the conservative one, and so that every grant made before this
     * column existed keeps exactly the meaning it was given.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false)
    private AuthorityKind kind = AuthorityKind.CONFIRM;

    /**
     * KNOWLEDGE, DECISION or CONSTITUTIONAL (ADR-095 §1, ADR-050 amendment 1).
     * Recorded only: no authority check reads it in Phase 1.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "form", nullable = false, updatable = false)
    private AuthorityForm form = AuthorityForm.KNOWLEDGE;

    @Column(name = "authority_level", nullable = false, updatable = false)
    private int authorityLevel;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    @Column(name = "granted_by", nullable = false, length = 160, updatable = false)
    private String grantedBy;

    @Column(name = "granted_at", nullable = false, updatable = false)
    private Instant grantedAt;

    @Column(name = "effective_from", nullable = false, updatable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to", updatable = false)
    private LocalDate effectiveTo;

    @Column(name = "revoked_by", length = 160)
    private String revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revocation_reason")
    private String revocationReason;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected AuthorityAssignment() {
    }

    AuthorityAssignment(String publicId, GrantAuthorityCommand command, String grantedBy,
                        Instant grantedAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.functionCode = command.functionCode().trim().toUpperCase(java.util.Locale.ROOT);
        this.domainCode = command.domainCode().trim().toLowerCase(java.util.Locale.ROOT);
        this.authorityLevel = command.authorityLevel();
        this.kind = command.kind();
        this.form = command.form();
        this.reason = command.reason();
        this.grantedBy = grantedBy;
        this.grantedAt = grantedAt;
        this.effectiveFrom = command.effectiveFrom();
        this.effectiveTo = command.effectiveTo();
    }

    /**
     * Whether this grant is in force on a date.
     *
     * <p>Revocation and expiry are different things and both end authority. A
     * revoked grant was withdrawn; an expired one simply ran out, which is what
     * a time-boxed delegation is supposed to do without anyone intervening.
     */
    public boolean isLiveOn(LocalDate date) {
        if (revokedAt != null) {
            return false;
        }
        return !effectiveFrom.isAfter(date)
                && (effectiveTo == null || !effectiveTo.isBefore(date));
    }

    /** Whether this grant covers a domain, wildcard included. */
    public boolean covers(String domain) {
        return WILDCARD.equals(domainCode)
                || domainCode.equalsIgnoreCase(domain == null ? null : domain.trim());
    }

    void revoke(String revokedBy, String reason, Instant at) {
        if (revokedAt != null) {
            throw new IllegalStateException(
                    "Authority %s was already revoked on %s.".formatted(publicId, revokedAt));
        }
        this.revokedBy = revokedBy;
        this.revocationReason = reason;
        this.revokedAt = at;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getFunctionCode() {
        return functionCode;
    }

    public AuthorityKind getKind() {
        return kind == null ? AuthorityKind.CONFIRM : kind;
    }

    public AuthorityForm getForm() {
        return form == null ? AuthorityForm.KNOWLEDGE : form;
    }

    /**
     * Whether this grant lacks the end date its form should carry (ADR-095 §1).
     * Reported, not enforced, in Phase 1.
     */
    public boolean isMissingRequiredEndDate() {
        return getForm().requiresEndDate() && effectiveTo == null;
    }

    public String getDomainCode() {
        return domainCode;
    }

    public int getAuthorityLevel() {
        return authorityLevel;
    }

    public String getReason() {
        return reason;
    }

    public String getGrantedBy() {
        return grantedBy;
    }

    public Instant getGrantedAt() {
        return grantedAt;
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    public LocalDate getEffectiveTo() {
        return effectiveTo;
    }

    public String getRevokedBy() {
        return revokedBy;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public String getRevocationReason() {
        return revocationReason;
    }

    public boolean isWildcard() {
        return WILDCARD.equals(domainCode);
    }
}
