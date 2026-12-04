package com.isc.edrak.constitution;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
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
 * One immutable version of a Constitution principle (specification section 13).
 *
 * <p>Section 13 gives each principle a "required agent/design interpretation" —
 * what an agent must actually do differently because the principle exists. That
 * is the field that makes a principle operable rather than decorative, so it is
 * required here.
 *
 * <p>{@code normativeTest} and {@code antiPatterns} are how a violation is
 * recognised. A principle nobody can test against is advice, and the M9 critic
 * will have nothing to check an experience with; capturing the test alongside
 * the principle means the standard and the way it is applied are validated
 * together, by the same authority, at the same time.
 */
@Entity
@Table(name = "constitution_version")
public class ConstitutionVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "principle_id", nullable = false, updatable = false)
    private ConstitutionPrinciple principle;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "title", nullable = false, length = 256, updatable = false)
    private String title;

    /** Section 13: what an agent must do differently because of this principle. */
    @Column(name = "interpretation", nullable = false, updatable = false)
    private String interpretation;

    /** How a violation is recognised. Null means not yet made testable. */
    @Column(name = "normative_test", updatable = false)
    private String normativeTest;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "anti_patterns", nullable = false, updatable = false)
    private List<String> antiPatterns;

    @Column(name = "owner_function", length = 64, updatable = false)
    private String ownerFunction;

    @Column(name = "authority_level", nullable = false)
    private int authorityLevel;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    /**
     * When the version takes effect; empty for at once. Set by the proposer, or at confirmation when the confirmation
     * is the owner's enactment, which takes effect after a notice (ADR-095 ruling 2): the only change after proposal.
     */
    @Column(name = "effective_from")
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "supersedes_version", updatable = false)
    private Long supersedesVersion;

    /**
     * The areas (domain codes) this version applies to, or {@code *} for all (V086). Meaningful for a vision
     * statement (ADR-068); experience and operating principles apply everywhere and carry {@code {*}}.
     */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "applies_to", nullable = false, updatable = false)
    private List<String> appliesTo;

    /**
     * The ECD-001 facet codes the evidence addressing a vision statement must carry besides {@code vision:<code>}
     * (V108; vision statements §5, condition 3). Empty for every other principle and for a statement that expects
     * none.
     */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "expects_facets", nullable = false, updatable = false)
    private List<String> expectsFacets;

    /** The edition of the document this version was written for (V073), e.g. "1.0". */
    @Column(name = "edition", length = 16, updatable = false)
    private String edition;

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

    protected ConstitutionVersion() {
    }

    ConstitutionVersion(ConstitutionPrinciple principle, long version, String title,
                        String interpretation, String normativeTest, List<String> antiPatterns,
                        Classification classification, String ownerFunction,
                        LocalDate effectiveFrom, Long supersedesVersion,
                        String createdBy, Instant createdAt) {
        this(principle, version, title, interpretation, normativeTest, antiPatterns, classification,
                ownerFunction, effectiveFrom, supersedesVersion, null, createdBy, createdAt);
    }

    ConstitutionVersion(ConstitutionPrinciple principle, long version, String title,
                        String interpretation, String normativeTest, List<String> antiPatterns,
                        Classification classification, String ownerFunction,
                        LocalDate effectiveFrom, Long supersedesVersion, String edition,
                        String createdBy, Instant createdAt) {
        this(principle, version, title, interpretation, normativeTest, antiPatterns, classification,
                ownerFunction, effectiveFrom, supersedesVersion, edition, List.of(ALL_AREAS), createdBy, createdAt);
    }

    ConstitutionVersion(ConstitutionPrinciple principle, long version, String title,
                        String interpretation, String normativeTest, List<String> antiPatterns,
                        Classification classification, String ownerFunction,
                        LocalDate effectiveFrom, Long supersedesVersion, String edition, List<String> appliesTo,
                        String createdBy, Instant createdAt) {
        this(principle, version, title, interpretation, normativeTest, antiPatterns, classification, ownerFunction,
                effectiveFrom, supersedesVersion, edition, appliesTo, null, createdBy, createdAt);
    }

    ConstitutionVersion(ConstitutionPrinciple principle, long version, String title,
                        String interpretation, String normativeTest, List<String> antiPatterns,
                        Classification classification, String ownerFunction,
                        LocalDate effectiveFrom, Long supersedesVersion, String edition, List<String> appliesTo,
                        List<String> expectsFacets, String createdBy, Instant createdAt) {
        this.expectsFacets = expectsFacets == null ? List.of() : List.copyOf(expectsFacets);
        this.appliesTo = appliesTo == null || appliesTo.isEmpty() ? List.of(ALL_AREAS) : List.copyOf(appliesTo);
        this.edition = edition;
        this.id = UUID.randomUUID();
        this.principle = principle;
        this.version = version;
        this.title = title;
        this.interpretation = interpretation;
        this.normativeTest = normativeTest;
        this.antiPatterns = antiPatterns == null ? List.of() : List.copyOf(antiPatterns);
        this.classification = classification;
        this.ownerFunction = ownerFunction;
        this.effectiveFrom = effectiveFrom;
        this.supersedesVersion = supersedesVersion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.state = LifecycleState.PROPOSED;
        this.authorityLevel = 0;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /** Every area: what {@code applies_to} holds for a principle that is not limited to some. */
    public static final String ALL_AREAS = "*";

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    /**
     * The areas are content only when they narrow the statement (V086): a principle applying everywhere hashes as
     * it did before applies_to existed, so no hash already stored stops matching. The expected facets likewise
     * (V108): content only when there are some.
     */
    private String canonicalContent() {
        var content = String.join(FIELD_SEPARATOR,
                title,
                interpretation,
                normativeTest == null ? "" : normativeTest,
                String.join(",", antiPatterns));
        var areas = appliesTo == null ? List.of(ALL_AREAS) : appliesTo;
        if (!areas.equals(List.of(ALL_AREAS))) {
            content = content + FIELD_SEPARATOR + String.join(",", areas);
        }
        var facets = expectsFacets == null ? List.<String>of() : expectsFacets;
        return facets.isEmpty() ? content : content + FIELD_SEPARATOR + "expects:" + String.join(",", facets);
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    principle.getPublicId(), version, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, int level, Instant at) {
        this.validatedBy = validator;
        this.authorityLevel = level;
        this.validatedAt = at;
    }

    /**
     * An enactment takes effect after its notice (ADR-095 ruling 2): on {@code from}, or on the proposer's own date if
     * that is later. Only while the version is still PROPOSED, as part of its confirmation.
     */
    void enactFrom(LocalDate from) {
        if (state != LifecycleState.PROPOSED) {
            throw new IllegalLifecycleTransitionException(principle.getPublicId(), version, state,
                    LifecycleState.CONFIRMED);
        }
        if (effectiveFrom == null || effectiveFrom.isBefore(from)) {
            this.effectiveFrom = from;
        }
    }

    void markSuperseded(LocalDate closedOn) {
        transitionTo(LifecycleState.SUPERSEDED);
        this.effectiveTo = closedOn;
    }

    public boolean isEffectiveOn(LocalDate date) {
        var startsBy = effectiveFrom == null || !effectiveFrom.isAfter(date);
        var endsAfter = effectiveTo == null || !effectiveTo.isBefore(date);
        return startsBy && endsAfter;
    }

    public UUID getId() {
        return id;
    }

    public ConstitutionPrinciple getPrinciple() {
        return principle;
    }

    public long getVersion() {
        return version;
    }

    public String getTitle() {
        return title;
    }

    public String getInterpretation() {
        return interpretation;
    }

    public String getNormativeTest() {
        return normativeTest;
    }

    public List<String> getAntiPatterns() {
        return antiPatterns;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public int getAuthorityLevel() {
        return authorityLevel;
    }

    public LifecycleState getState() {
        return state;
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

    public String getContentHash() {
        return contentHash;
    }

    public Long getSupersedesVersion() {
        return supersedesVersion;
    }

    public String getEdition() {
        return edition;
    }

    public List<String> getAppliesTo() {
        return appliesTo == null ? List.of(ALL_AREAS) : appliesTo;
    }

    public List<String> getExpectsFacets() {
        return expectsFacets == null ? List.of() : expectsFacets;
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
