package com.isc.edrak.knowledge;

import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.source.SourceFragment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable versioned knowledge content (section 6.3).
 *
 * <p>Section 6.4 forbids updating the semantic content of a CONFIRMED version.
 * That rule is enforced structurally rather than by convention: every semantic
 * column is mapped {@code updatable = false}, so Hibernate cannot emit an
 * UPDATE for them at all. Only lifecycle and validation columns are mutable,
 * and each mutation goes through a guarded transition method below.
 */
@Entity
@Table(name = "knowledge_version")
public class KnowledgeVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "knowledge_id", nullable = false, updatable = false)
    private KnowledgeEntry entry;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "title", nullable = false, updatable = false)
    private String title;

    @Column(name = "content", nullable = false, updatable = false)
    private String content;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "structured_content", updatable = false)
    private Map<String, Object> structuredContent;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private String[] domainCodes = new String[0];

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "concept_codes", nullable = false, updatable = false)
    private String[] conceptCodes = new String[0];

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Column(name = "authority_level", nullable = false)
    private int authorityLevel;

    @Column(name = "owner_function", length = 64)
    private String ownerFunction;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "effective_from", updatable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @Column(name = "confidence", updatable = false)
    private BigDecimal confidence;

    @Column(name = "supersedes_version", updatable = false)
    private Long supersedesVersion;

    /** Null for a person; EXTERNAL_AGENT for an outside agent's suggestion (V072). */
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "origin", length = 32, updatable = false)
    private KnowledgeOrigin origin;

    /** The {@code ENR-} request an external suggestion came from. */
    @Column(name = "origin_ref", updatable = false)
    private String originRef;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "signature", updatable = false)
    private String signature;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "validated_by", length = 160)
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
            name = "knowledge_version_source_ref",
            joinColumns = @JoinColumn(name = "knowledge_version_id"),
            inverseJoinColumns = @JoinColumn(name = "source_fragment_id"))
    private Set<SourceFragment> sourceRefs = new LinkedHashSet<>();

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    /**
     * Who withdrew this version and on what words (ADR-081), read from
     * {@code proposal_withdrawal} the first time it is asked, and only of a
     * WITHDRAWN version.
     */
    @jakarta.persistence.Transient
    private com.isc.edrak.withdrawal.Withdrawal withdrawal;

    protected KnowledgeVersion() {
    }

    KnowledgeVersion(KnowledgeEntry entry, long version, String title, String content,
                     Map<String, Object> structuredContent, List<String> domainCodes,
                     List<String> conceptCodes, Classification classification,
                     LocalDate effectiveFrom, LocalDate effectiveTo, BigDecimal confidence,
                     Long supersedesVersion, String ownerFunction, String createdBy,
                     Instant createdAt) {
        this.id = UUID.randomUUID();
        this.entry = entry;
        this.version = version;
        this.title = title;
        this.content = content;
        this.structuredContent = structuredContent;
        this.domainCodes = domainCodes == null ? new String[0] : domainCodes.toArray(String[]::new);
        this.conceptCodes = conceptCodes == null ? new String[0] : conceptCodes.toArray(String[]::new);
        this.classification = classification;
        this.effectiveFrom = effectiveFrom;
        this.effectiveTo = effectiveTo;
        this.confidence = confidence;
        this.supersedesVersion = supersedesVersion;
        this.ownerFunction = ownerFunction;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        // A proposal is never born authoritative (section 2).
        this.state = LifecycleState.PROPOSED;
        this.authorityLevel = 0;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * Field separator for the content hash basis.
     *
     * <p>ASCII RECORD SEPARATOR, and a deliberate choice rather than an empty
     * string. Concatenating fields without a delimiter makes the boundaries
     * ambiguous: a title of "ab" with content "c" would hash identically to a
     * title of "a" with content "bc", so a shift across a field boundary would
     * go undetected by the very check meant to detect tampering. The separator
     * cannot occur in the fields it separates, because it is a control
     * character that no parser emits and no author types.
     *
     * <p>It is named here because section 17 expects a SHA-256 integrity check
     * an independent party can reproduce. A hash basis is a contract, and a
     * contract nobody can read is not one — this constant was previously an
     * invisible character inside a string literal, which made every hash
     * unreproducible outside this class.
     */
    private static final String FIELD_SEPARATOR = "\u001E";

    /**
     * The exact text the content hash covers:
     *
     * <pre>
     * title US content US structuredContent US domainCodes US conceptCodes
     * </pre>
     *
     * where US is {@link #FIELD_SEPARATOR}, absent structured content
     * contributes an empty field, and the code arrays are joined with commas in
     * stored order. Anything included here is frozen for the life of the
     * version; changing the basis invalidates every stored hash and is a
     * migration, not an edit.
     */
    private String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                title,
                content,
                structuredContent == null ? "" : String.valueOf(structuredContent),
                String.join(",", domainCodes),
                String.join(",", conceptCodes));
    }

    /** Verifies stored content against its recorded hash (section 11, step 10). */
    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    /**
     * Marks a version not yet saved as an external agent's suggestion, at
     * {@link com.isc.edrak.common.ExternalSuggestion#CONFIDENCE} whatever the
     * command said. Not in the content hash: where a version came from is not
     * what it says, and a hash that moved with it would make an adopted
     * suggestion look altered.
     */
    void suggestedBy(com.isc.edrak.common.ExternalSuggestion suggestion) {
        this.origin = KnowledgeOrigin.EXTERNAL_AGENT;
        this.originRef = suggestion.enrichmentRef();
        this.confidence = com.isc.edrak.common.ExternalSuggestion.CONFIDENCE;
    }

    public KnowledgeOrigin getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(entry.getPublicId(), version, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, int level, Instant at) {
        this.validatedBy = validator;
        this.authorityLevel = level;
        this.validatedAt = at;
    }

    /**
     * Closes this version's effective window when a newer version takes over.
     * The superseding version records the link in its own supersedesVersion.
     */
    void markSuperseded(LocalDate effectiveTo) {
        transitionTo(LifecycleState.SUPERSEDED);
        this.effectiveTo = effectiveTo;
    }

    /**
     * Attaches an evidence span. Permitted only while the version is still a
     * proposal: once confirmed, its grounding is part of the frozen record and
     * changing it would silently alter what the confirmation approved.
     */
    public void addSourceRef(SourceFragment fragment) {
        if (state != LifecycleState.PROPOSED) {
            throw new IllegalStateException(
                    "Evidence cannot be attached to %s version %d in state %s."
                            .formatted(entry.getPublicId(), version, state));
        }
        sourceRefs.add(fragment);
    }

    public UUID getId() {
        return id;
    }

    public KnowledgeEntry getEntry() {
        return entry;
    }

    public long getVersion() {
        return version;
    }

    public String getTitle() {
        return title;
    }

    public String getContent() {
        return content;
    }

    public Map<String, Object> getStructuredContent() {
        return structuredContent;
    }

    public List<String> getDomainCodes() {
        return List.of(domainCodes);
    }

    public List<String> getConceptCodes() {
        return List.of(conceptCodes);
    }

    public LifecycleState getState() {
        return state;
    }

    public int getAuthorityLevel() {
        return authorityLevel;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public Classification getClassification() {
        return classification;
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    public LocalDate getEffectiveTo() {
        return effectiveTo;
    }

    public BigDecimal getConfidence() {
        return confidence;
    }

    public Long getSupersedesVersion() {
        return supersedesVersion;
    }

    public String getContentHash() {
        return contentHash;
    }

    public String getSignature() {
        return signature;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getValidatedBy() {
        return validatedBy;
    }

    public Instant getValidatedAt() {
        return validatedAt;
    }

    public Set<SourceFragment> getSourceRefs() {
        return Set.copyOf(sourceRefs);
    }

    /**
     * Section 6.2: default recall returns CONFIRMED versions that are in force
     * on the given date.
     */
    public boolean isEffectiveOn(LocalDate date) {
        var startsBy = effectiveFrom == null || !effectiveFrom.isAfter(date);
        var endsAfter = effectiveTo == null || !effectiveTo.isBefore(date);
        return startsBy && endsAfter;
    }

    /** Who withdrew this version and on what words (ADR-081); null unless it is WITHDRAWN. */
    public com.isc.edrak.withdrawal.Withdrawal getWithdrawal() {
        if (state != LifecycleState.WITHDRAWN) {
            return null;
        }
        if (withdrawal == null) {
            withdrawal = com.isc.edrak.withdrawal.Withdrawal.of(com.isc.edrak.withdrawal.ProposalKind.KNOWLEDGE,
                    entry.getPublicId(), version);
        }
        return withdrawal;
    }
}
