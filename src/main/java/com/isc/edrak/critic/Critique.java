package com.isc.edrak.critic;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * One evaluation of one experience against the Constitution (section 13).
 *
 * <p>Stored rather than computed and discarded. A critique is evidence about a
 * moment: which principles were confirmed then, what the assembly said then,
 * and what was flagged. Recomputing it later against a revised Constitution
 * would silently rewrite the history of what an author was told, and the
 * question "was this design approved knowing that?" would stop being
 * answerable.
 *
 * <p>{@code principlesDeferred} is kept for the same reason. A critique that
 * found nothing under six principles has not been checked against the seventh,
 * and a reader deserves to know which.
 */
@Entity
@Table(name = "critique")
public class Critique {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "experience_id", nullable = false, updatable = false)
    private UUID experienceId;

    @Column(name = "experience_version", nullable = false, updatable = false)
    private long experienceVersion;

    @Column(name = "assembly_version_id", updatable = false)
    private UUID assemblyVersionId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "principles_checked", nullable = false, updatable = false)
    private List<String> principlesChecked;

    /**
     * The other two inputs a verdict depends on — the confirmed principles and
     * the decisions confirmed for this experience — as one digest, so a
     * critique can be reused until one of them changes rather than until a
     * clock runs out. Null on rows written before the column existed; those
     * are never reused.
     */
    @Column(name = "inputs_digest", length = 64, updatable = false)
    private String inputsDigest;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "principles_deferred", nullable = false, updatable = false)
    private List<String> principlesDeferred;

    @Column(name = "violation_count", nullable = false, updatable = false)
    private int violationCount;

    @Column(name = "advisory_count", nullable = false, updatable = false)
    private int advisoryCount;

    @Column(name = "requested_by", nullable = false, length = 160, updatable = false)
    private String requestedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @OneToMany(mappedBy = "critique", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    private Set<CritiqueFinding> findings = new LinkedHashSet<>();

    protected Critique() {
    }

    Critique(String publicId, UUID experienceId, long experienceVersion, UUID assemblyVersionId,
             List<String> principlesChecked, List<String> principlesDeferred,
             List<CritiqueFindingDraft> drafts, String requestedBy, Instant createdAt, String inputsDigest) {
        this.inputsDigest = inputsDigest;
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.experienceId = experienceId;
        this.experienceVersion = experienceVersion;
        this.assemblyVersionId = assemblyVersionId;
        this.principlesChecked = List.copyOf(principlesChecked);
        this.principlesDeferred = List.copyOf(principlesDeferred);
        this.requestedBy = requestedBy;
        this.createdAt = createdAt;
        var ordinal = 0;
        for (var draft : drafts) {
            findings.add(new CritiqueFinding(this, draft, ordinal++));
        }
        this.violationCount = (int) drafts.stream()
                .filter(draft -> draft.severity() == CritiqueFindingDraft.Severity.VIOLATION)
                .count();
        this.advisoryCount = drafts.size() - violationCount;
    }

    public String getInputsDigest() {
        return inputsDigest;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public UUID getExperienceId() {
        return experienceId;
    }

    public long getExperienceVersion() {
        return experienceVersion;
    }

    public UUID getAssemblyVersionId() {
        return assemblyVersionId;
    }

    public List<String> getPrinciplesChecked() {
        return principlesChecked;
    }

    public List<String> getPrinciplesDeferred() {
        return principlesDeferred;
    }

    public int getViolationCount() {
        return violationCount;
    }

    public int getAdvisoryCount() {
        return advisoryCount;
    }

    public String getRequestedBy() {
        return requestedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Violations first: an author reading the top of the list should see the worst. */
    public List<CritiqueFinding> getFindings() {
        return findings.stream()
                .sorted(java.util.Comparator
                        .comparing((CritiqueFinding finding) -> finding.getSeverity().equals("ADVISORY"))
                        .thenComparingInt(CritiqueFinding::getOrdinal))
                .toList();
    }
}
