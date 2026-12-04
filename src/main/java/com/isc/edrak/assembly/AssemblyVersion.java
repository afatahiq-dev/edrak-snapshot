package com.isc.edrak.assembly;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

/**
 * One version of an assembly: the canonical EAL document (section 14).
 *
 * <p>Section 6.1 settles what is canonical here — "assembly_node / edge:
 * Normalized representation for validation/querying; EAL remains canonical
 * document". The text an author wrote is the record. The nodes and edges are
 * derived from it, and the content hash covers the text alone, so an assembly
 * confirmed today can be shown to be byte-for-byte what was approved even if
 * the derivation logic changes.
 *
 * <p>Section 14.1's fifth rule — "Assembly version is immutable once CONFIRMED"
 * — is why the document is {@code updatable = false} and why a change is a new
 * version rather than an edit.
 */
@Entity
@Table(name = "assembly_version")
public class AssemblyVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assembly_id", nullable = false, updatable = false)
    private Assembly assembly;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    /** The EAL text exactly as written. Canonical (section 6.1). */
    @Column(name = "eal_document", nullable = false, updatable = false)
    private String ealDocument;

    /**
     * The experience version this was composed against. An assembly is a
     * composition for a specific definition of the experience, and a redesign
     * can invalidate it — recording which one lets a reader tell whether it
     * still applies.
     */
    @Column(name = "experience_version", nullable = false, updatable = false)
    private long experienceVersion;

    @Column(name = "intent", length = 256, updatable = false)
    private String intent;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "principle_codes", nullable = false, updatable = false)
    private List<String> principleCodes;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "preconditions", nullable = false, updatable = false)
    private List<String> preconditions;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "success_requires", nullable = false, updatable = false)
    private List<String> successRequires;

    /**
     * What the validator found. Kept because it is what makes a confirmed
     * assembly explainable later: one confirmed with two declared capability
     * gaps was an accepted risk, and a reader who cannot see that will mistake
     * it for an oversight.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "validation_report", nullable = false)
    private Map<String, Object> validationReport;

    @Column(name = "valid", nullable = false)
    private boolean valid;

    /**
     * Sets rather than lists, so both can be fetch-joined in one query.
     * Hibernate refuses to fetch two bags at once, and an assembly without its
     * steps is not an assembly — a caller that receives one expects to read
     * them. Document order is restored by {@link #getNodes()} from the stored
     * ordinal rather than by relying on collection order.
     */
    @OneToMany(mappedBy = "assemblyVersion", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    private Set<AssemblyNode> nodes = new LinkedHashSet<>();

    @OneToMany(mappedBy = "assemblyVersion", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    private Set<AssemblyEdge> edges = new LinkedHashSet<>();

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "authority_level", nullable = false)
    private int authorityLevel;

    @Column(name = "owner_function", length = 64, updatable = false)
    private String ownerFunction;

    @Column(name = "effective_from", updatable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "supersedes_version", updatable = false)
    private Long supersedesVersion;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "validated_by", length = 160)
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected AssemblyVersion() {
    }

    AssemblyVersion(Assembly assembly, long version, String ealDocument, EalDocument parsed,
                    Classification classification, String ownerFunction, LocalDate effectiveFrom,
                    Long supersedesVersion, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.assembly = assembly;
        this.version = version;
        this.ealDocument = ealDocument;
        this.experienceVersion = parsed.version();
        this.intent = parsed.intent();
        this.principleCodes = List.copyOf(parsed.constitution());
        this.preconditions = List.copyOf(parsed.preconditions());
        this.successRequires = List.copyOf(parsed.successRequires());
        this.validationReport = Map.of();
        this.valid = false;
        this.classification = classification;
        this.ownerFunction = ownerFunction;
        this.effectiveFrom = effectiveFrom;
        this.supersedesVersion = supersedesVersion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.state = LifecycleState.PROPOSED;
        this.authorityLevel = 0;
        // The document alone. Deriving the hash from the parsed model would
        // make it depend on the parser, so an unchanged assembly would appear
        // to have been tampered with the moment the parser was improved.
        this.contentHash = ContentHash.sha256Hex(ealDocument);
    }

    /** Verifies the stored document against its recorded hash (section 11, step 10). */
    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(ealDocument));
    }

    void recordValidation(Map<String, Object> report, boolean valid) {
        this.validationReport = report;
        this.valid = valid;
    }

    /**
     * Drops the derivation. Separate from {@link #replaceDerived} because the
     * two must not happen in one flush: orphan removal issues its deletes after
     * the inserts, so re-deriving an unchanged document would insert a node
     * whose key still belongs to the row about to be deleted, and the unique
     * constraint would reject it.
     */
    void clearDerived() {
        nodes.clear();
        edges.clear();
    }

    void replaceDerived(List<AssemblyNode> derivedNodes, List<AssemblyEdge> derivedEdges) {
        nodes.addAll(derivedNodes);
        edges.addAll(derivedEdges);
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    assembly.getPublicId(), version, state, target);
        }
        this.state = target;
    }

    void recordDecision(String validator, int level, Instant at) {
        this.validatedBy = validator;
        this.authorityLevel = level;
        this.validatedAt = at;
    }

    void markSuperseded(LocalDate closedOn) {
        transitionTo(LifecycleState.SUPERSEDED);
        this.effectiveTo = closedOn;
    }

    public UUID getId() {
        return id;
    }

    public Assembly getAssembly() {
        return assembly;
    }

    public long getVersion() {
        return version;
    }

    public String getEalDocument() {
        return ealDocument;
    }

    public long getExperienceVersion() {
        return experienceVersion;
    }

    public String getIntent() {
        return intent;
    }

    public List<String> getPrincipleCodes() {
        return principleCodes;
    }

    public List<String> getPreconditions() {
        return preconditions;
    }

    public List<String> getSuccessRequires() {
        return successRequires;
    }

    public Map<String, Object> getValidationReport() {
        return validationReport;
    }

    public boolean isValid() {
        return valid;
    }

    /** The steps in the order the author wrote them (section 14). */
    public List<AssemblyNode> getNodes() {
        return nodes.stream()
                .sorted(java.util.Comparator.comparingInt(AssemblyNode::getOrdinal))
                .toList();
    }

    /** Ordered for a stable reading: an edge list that reshuffles reads as change. */
    public List<AssemblyEdge> getEdges() {
        return edges.stream()
                .sorted(java.util.Comparator.comparing(AssemblyEdge::getFromNodeKey)
                        .thenComparing(AssemblyEdge::getToNodeKey)
                        .thenComparing(AssemblyEdge::getOutcome))
                .toList();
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

    public Long getSupersedesVersion() {
        return supersedesVersion;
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
}
