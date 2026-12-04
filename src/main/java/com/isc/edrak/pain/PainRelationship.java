package com.isc.edrak.pain;

import com.isc.edrak.experience.Experience;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An evidenced edge between one pain and one experience, {@code PREL-########}
 * (ISC Ontology v1 §4.1, §5, §6, §7; ADR-046 amendment 1).
 *
 * <p>Rules this row carries:
 * <ul>
 *   <li><strong>Ontology version is immutable.</strong> {@code ontologyId},
 *       {@code ontologyVersion} and {@code relationType} are stamped when the
 *       edge is proposed and never change; the edge means forever what it meant
 *       under the semantics it was confirmed under. Moving it to a new ontology
 *       version is an explicit, governed act that writes a new edge.</li>
 *   <li><strong>Asserted is not true.</strong> Only {@link RelationProvenance#ASSERTED}
 *       is written in this cut. The evidence quote establishes that someone said
 *       it; the edge enters PROPOSED.</li>
 *   <li><strong>Every affected area confirms.</strong> {@code affectedAreaCodes} is
 *       fixed at proposal: the pain's area plus the experience's areas. The edge
 *       becomes CONFIRMED only when each has a
 *       {@link PainRelationshipConfirmation}; a same-area edge needs one. Agents
 *       never confirm, and a proposer confirming their own edge is the
 *       implementer's call to refuse as other objects do.</li>
 *   <li><strong>One live edge</strong> per (type, pain, experience):
 *       {@code ux_pain_relationship_live}.</li>
 *   <li><strong>Merge re-points by replacement.</strong> When a pain is merged
 *       away its live edges are ARCHIVED and re-written against the survivor
 *       with {@code repointedFrom} naming the old row, same type, ontology
 *       version, provenance, evidence and state (a confirmed edge keeps its
 *       confirmations, copied); if the survivor already has a live edge of that
 *       type to that experience, the old one is only archived.</li>
 * </ul>
 *
 * <p>Stored pain-first whatever the direction; {@link PainRelationType#direction()}
 * says which end the edge starts from. Not projected anywhere (ruling M(c)).
 */
@Entity
@Table(name = "pain_relationship")
public class PainRelationship {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "ontology_id", nullable = false, length = 64, updatable = false)
    private String ontologyId;

    @Column(name = "ontology_version", nullable = false, updatable = false)
    private int ontologyVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "relation_type", nullable = false, length = 64, updatable = false)
    private PainRelationType relationType;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pain_id", nullable = false, updatable = false)
    private Pain pain;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "experience_id", nullable = false, updatable = false)
    private Experience experience;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private PainRelationshipState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "provenance", nullable = false, length = 32, updatable = false)
    private RelationProvenance provenance;

    /** {@code {"quote": "...", "speakerFunction": "...", "sourceRefs": [...]}} as proposed. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", nullable = false, updatable = false)
    private Map<String, Object> evidence;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "affected_area_codes", nullable = false, updatable = false)
    private List<String> affectedAreaCodes;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 32, updatable = false)
    private PainOrigin origin;

    @Column(name = "origin_ref", length = 128, updatable = false)
    private String originRef;

    @Column(name = "proposed_by", nullable = false, length = 160, updatable = false)
    private String proposedBy;

    @Column(name = "proposed_at", nullable = false, updatable = false)
    private Instant proposedAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "rejected_by", length = 160)
    private String rejectedBy;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Column(name = "archived_by", length = 160)
    private String archivedBy;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(name = "archive_reason")
    private String archiveReason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repointed_from", updatable = false)
    private PainRelationship repointedFrom;

    /**
     * On what the link was confirmed, when not by people area by area (V185): CORE_PAIN_CONFIRMED_EXPERIENCE or
     * HELIX_LINK; null for a person's confirmation.
     */
    @Column(name = "confirmation_basis", length = 40)
    private String confirmationBasis;

    /** The ENR- whose verdict confirmed it (HELIX_LINK); null otherwise. */
    @Column(name = "confirmation_ref", length = 16)
    private String confirmationRef;

    /** Who unlinked it on demand (V185); an unlinked pair is never confirmed automatically again. */
    @Column(name = "unlinked_by")
    private String unlinkedBy;

    @Column(name = "unlinked_at")
    private Instant unlinkedAt;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected PainRelationship() {
    }

    /**
     * A new ASSERTED edge, PROPOSED, under {@code isc.pain} v1. The evidence map
     * must carry a non-blank {@code quote} (the database checks it too).
     */
    PainRelationship(String publicId, PainRelationType relationType, Pain pain, Experience experience,
                     Map<String, Object> evidence, List<String> affectedAreaCodes, PainOrigin origin,
                     String originRef, PainRelationship repointedFrom, String proposedBy, Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.ontologyId = PainRelationType.ONTOLOGY_ID;
        this.ontologyVersion = PainRelationType.ONTOLOGY_VERSION;
        this.relationType = relationType;
        this.pain = pain;
        this.experience = experience;
        this.state = PainRelationshipState.PROPOSED;
        this.provenance = RelationProvenance.ASSERTED;
        this.evidence = new java.util.LinkedHashMap<>(evidence);
        this.affectedAreaCodes = List.copyOf(affectedAreaCodes);
        this.origin = origin;
        this.originRef = originRef;
        this.repointedFrom = repointedFrom;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
    }

    void transitionTo(PainRelationshipState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalStateException("Pain relationship %s cannot move from %s to %s."
                    .formatted(publicId, state, target));
        }
        this.state = target;
    }

    /** Called once every affected area has confirmed. */
    void markConfirmed(Instant at) {
        transitionTo(PainRelationshipState.CONFIRMED);
        this.confirmedAt = at;
    }

    void markRejected(String by, Instant at, String reason) {
        transitionTo(PainRelationshipState.REJECTED);
        this.rejectedBy = by;
        this.rejectedAt = at;
        this.rejectionReason = reason;
    }

    void markArchived(String by, Instant at, String reason) {
        transitionTo(PainRelationshipState.ARCHIVED);
        this.archivedBy = by;
        this.archivedAt = at;
        this.archiveReason = reason;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getOntologyId() {
        return ontologyId;
    }

    public int getOntologyVersion() {
        return ontologyVersion;
    }

    public PainRelationType getRelationType() {
        return relationType;
    }

    public Pain getPain() {
        return pain;
    }

    public Experience getExperience() {
        return experience;
    }

    public PainRelationshipState getState() {
        return state;
    }

    public RelationProvenance getProvenance() {
        return provenance;
    }

    public Map<String, Object> getEvidence() {
        return evidence;
    }

    public List<String> getAffectedAreaCodes() {
        return affectedAreaCodes;
    }

    public PainOrigin getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
    }

    public String getProposedBy() {
        return proposedBy;
    }

    public Instant getProposedAt() {
        return proposedAt;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public String getRejectedBy() {
        return rejectedBy;
    }

    public Instant getRejectedAt() {
        return rejectedAt;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public String getArchivedBy() {
        return archivedBy;
    }

    public Instant getArchivedAt() {
        return archivedAt;
    }

    public String getArchiveReason() {
        return archiveReason;
    }

    public PainRelationship getRepointedFrom() {
        return repointedFrom;
    }

    public String getConfirmationBasis() {
        return confirmationBasis;
    }

    public String getConfirmationRef() {
        return confirmationRef;
    }

    public String getUnlinkedBy() {
        return unlinkedBy;
    }

    public Instant getUnlinkedAt() {
        return unlinkedAt;
    }

    /** Confirmed in EdrakQi's name on {@code basis} (V185), every area at once. */
    void markConfirmedOn(String basis, String ref, Instant at) {
        markConfirmed(at);
        this.confirmationBasis = basis;
        this.confirmationRef = ref;
    }

    /** Unlinked on demand by a person with authority over one of its areas (V185): archived, and marked so. */
    void markUnlinked(String by, Instant at, String reason) {
        markArchived(by, at, reason);
        this.unlinkedBy = by;
        this.unlinkedAt = at;
    }
}
