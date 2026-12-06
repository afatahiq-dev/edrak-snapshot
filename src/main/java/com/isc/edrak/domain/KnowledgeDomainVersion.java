package com.isc.edrak.domain;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One immutable version of a domain's definition.
 *
 * <p>The field that earns this table is {@code confirmationAuthorities}. It is
 * what makes a domain governed rather than descriptive, and it is why an
 * unconfirmed domain must not establish confirmation authority: until somebody
 * has agreed that list, "who may confirm here" has no answer, and an object
 * routed to an unanswered question is one anyone might confirm.
 */
@Entity
@Table(name = "knowledge_domain_version")
public class KnowledgeDomainVersion {

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "domain_id", nullable = false, updatable = false)
    private KnowledgeDomain domain;

    @Column(nullable = false, updatable = false)
    private long version;

    @Column(nullable = false, updatable = false)
    private String name;

    @Column(nullable = false, updatable = false)
    private String description;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, updatable = false)
    private List<String> aliases = List.of();

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "confirmation_authorities", nullable = false, updatable = false)
    private List<String> confirmationAuthorities = List.of();

    /**
     * ADR-029. Governance metadata beside classification, deliberately outside
     * the content hash: the hash covers what the domain says, and every seeded
     * definition keeps its hash; a change of kind is a new version like any
     * other change of governance.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, length = 16)
    private DomainKind kind = DomainKind.BUSINESS;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private LifecycleState state;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Classification classification;

    @Column(name = "authority_level", nullable = false)
    private int authorityLevel;

    @Column(name = "owner_function", updatable = false)
    private String ownerFunction;

    @Column(name = "effective_from", updatable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @Column(name = "content_hash", nullable = false, updatable = false)
    private String contentHash;

    @Column(name = "supersedes_version", updatable = false)
    private Long supersedesVersion;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "validated_by")
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    /**
     * On what it was decided: null for a person, {@code HELIX_DOMAIN} on Helix's judgement (V184) — the version Helix
     * judged real and confirmed, or an older proposal of the same domain that confirmation closed as overtaken.
     */
    @Column(name = "confirmation_basis", length = 32)
    private String confirmationBasis;

    /** The {@code ENR-} whose judgement decided it, with {@code HELIX_DOMAIN}. */
    @Column(name = "confirmation_ref", length = 16)
    private String confirmationRef;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected KnowledgeDomainVersion() {
    }

    public KnowledgeDomainVersion(KnowledgeDomain domain, long version, String name,
                                  String description, List<String> aliases,
                                  List<String> confirmationAuthorities,
                                  Classification classification, String ownerFunction,
                                  LocalDate effectiveFrom, LocalDate effectiveTo,
                                  String createdBy, Instant createdAt) {
        this(domain, version, name, description, aliases, confirmationAuthorities, DomainKind.BUSINESS,
                classification, ownerFunction, effectiveFrom, effectiveTo, createdBy, createdAt);
    }

    public KnowledgeDomainVersion(KnowledgeDomain domain, long version, String name,
                                  String description, List<String> aliases,
                                  List<String> confirmationAuthorities, DomainKind kind,
                                  Classification classification, String ownerFunction,
                                  LocalDate effectiveFrom, LocalDate effectiveTo,
                                  String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.kind = kind == null ? DomainKind.BUSINESS : kind;
        this.domain = domain;
        this.version = version;
        this.name = name;
        this.description = description;
        this.aliases = aliases == null ? List.of() : List.copyOf(aliases);
        this.confirmationAuthorities = confirmationAuthorities == null
                ? List.of() : List.copyOf(confirmationAuthorities);
        this.state = LifecycleState.PROPOSED;
        this.classification = classification == null ? Classification.INTERNAL : classification;
        this.authorityLevel = 0;
        this.ownerFunction = ownerFunction;
        this.effectiveFrom = effectiveFrom;
        this.effectiveTo = effectiveTo;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * The exact text the content hash covers, in this order: name, description,
     * aliases, confirmation authorities.
     *
     * <p>The authorities are in the basis deliberately. Changing who may confirm
     * in a domain is the most consequential edit this object supports, and a
     * hash that did not cover it would let that change pass as the same
     * definition.
     */
    private String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                name,
                description,
                String.join(",", aliases),
                String.join(",", confirmationAuthorities));
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    /**
     * C-06: a domain version moves by the same table as every governed object ({@link LifecycleState}), here and
     * nowhere else; the registry's own checks give the reason a person reads, this refuses what they missed.
     */
    private void moveTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new com.isc.edrak.governance.IllegalLifecycleTransitionException(domain.getCode(), version, state,
                    target);
        }
        this.state = target;
    }

    void confirm(String by, Instant at, int grantedAuthority) {
        moveTo(LifecycleState.CONFIRMED);
        this.validatedBy = by;
        this.validatedAt = at;
        this.authorityLevel = grantedAuthority;
    }

    /** Confirmed on Helix's judgement (the owner, 28 November 2026), citing the ENR- that made it. */
    void confirmOnHelix(String by, Instant at, String enrichmentRef) {
        confirm(by, at, 0);
        this.confirmationBasis = DomainRegistryService.HELIX_BASIS;
        this.confirmationRef = enrichmentRef;
    }

    public String getConfirmationBasis() {
        return confirmationBasis;
    }

    public String getConfirmationRef() {
        return confirmationRef;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    void reject(String by, Instant at) {
        moveTo(LifecycleState.REJECTED);
        this.validatedBy = by;
        this.validatedAt = at;
    }

    /**
     * Closed as overtaken when a newer version of the same domain was confirmed on Helix's judgement (C-03): rejected
     * in EdrakQi's name, citing the ENR- that decided it, so it reads as Helix's judgement and not as anyone's review.
     */
    void overtakenOnHelix(String by, Instant at, String enrichmentRef) {
        reject(by, at);
        this.confirmationBasis = DomainRegistryService.HELIX_BASIS;
        this.confirmationRef = enrichmentRef;
    }

    /** The confirmed definition stands down for a newer confirmed one. */
    void supersede(Instant at) {
        moveTo(LifecycleState.SUPERSEDED);
        this.effectiveTo = java.time.LocalDate.ofInstant(at, java.time.ZoneOffset.UTC);
    }

    public UUID getId() {
        return id;
    }

    public KnowledgeDomain getDomain() {
        return domain;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public List<String> getAliases() {
        return aliases;
    }

    public DomainKind getKind() {
        return kind;
    }

    public List<String> getConfirmationAuthorities() {
        return confirmationAuthorities;
    }

    public LifecycleState getState() {
        return state;
    }

    public Classification getClassification() {
        return classification;
    }

    public int getAuthorityLevel() {
        return authorityLevel;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    public LocalDate getEffectiveTo() {
        return effectiveTo;
    }

    public String getContentHash() {
        return contentHash;
    }

    public String getValidatedBy() {
        return validatedBy;
    }
}
