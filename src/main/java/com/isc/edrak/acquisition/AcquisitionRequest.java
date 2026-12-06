package com.isc.edrak.acquisition;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One thing EdrakQi has asked the enterprise to find (ruling B, §5).
 *
 * <p>EdrakQi manufactures and governs experiences; the enterprise holds the
 * knowledge and collects the operational data. An experience is whole when its
 * sixteen facets are covered, and which are not is a fact EdrakQi can read off
 * its own records. This object is the step that was missing: addressing that
 * fact to the enterprise as a task that stays open until someone answers it.
 *
 * <p>It adds no cognition. The trigger is a rule over governed state, the
 * answer is a proposal like any other, and the closure is a confirmation like
 * any other.
 */
@Entity
@Table(name = "acquisition_request")
public class AcquisitionRequest {

    @Id
    private UUID id;

    @Column(name = "public_id", nullable = false, updatable = false)
    private String publicId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AcquisitionState state;

    @Column(name = "for_cycle", nullable = false, updatable = false)
    private String forCycle;

    @Column(name = "for_cycle_version", updatable = false)
    private Long forCycleVersion;

    @Column(name = "check_rule", nullable = false, updatable = false)
    private String checkRule;

    @Column(name = "facet_code", updatable = false)
    private String facetCode;

    @Column(name = "domain_code", nullable = false, updatable = false)
    private String domainCode;

    @Column(nullable = false, updatable = false)
    private String needed;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "acceptable_evidence", nullable = false, updatable = false)
    private List<String> acceptableEvidence;

    @Column(name = "confirmed_by", updatable = false)
    private String confirmedBy;

    /**
     * The function that owes this answer, from a SUPPLY authority grant over
     * the domain — distinct from {@link #confirmedBy}, which decides whether
     * what comes back is true.
     *
     * <p>Null when nobody has been made answerable for the domain yet. The
     * request still stands: a gap in an experience is real whether or not a
     * party has been named for it, and the delegation says the addressee is
     * unassigned rather than hiding it.
     */
    /**
     * The function that owes this answer, from a SUPPLY authority grant over the
     * domain (ADR-050).
     *
     * <p>Write-once rather than immutable, and the distinction is the whole
     * point. Once a party has been named, the ask does not change meaning
     * later: a grant revoked next month does not retrospectively rewrite who
     * was asked. But <em>null</em> is not a decision — it is a request that
     * reached nobody because nobody had been made answerable yet. Filling it in
     * when a validator finally grants the obligation addresses a question that
     * was never addressed, which is the opposite of rewriting one.
     *
     * <p>Without that, every request commissioned before its domain had a
     * supplier would stay unaddressable for good. Measured on staging the
     * moment this shipped: 15 open requests, 0 addressed.
     */
    @Column(name = "answer_owed_by")
    private String answerOwedBy;

    /**
     * The enterprise authority the conduit asserts this answer came from.
     * An assertion, not evidence — see {@link #answeredBy(String, String, Instant)}.
     */
    @Column(name = "answered_on_authority_of", length = 64)
    private String answeredOnAuthorityOf;

    /**
     * Whether the party owing this answer is a person to interview or a
     * capability to call. Null when nobody is answerable, or when the
     * answerer came from a SUPPLY grant — which names a function and cannot
     * say which of the two it is.
     */
    @Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "answer_owed_by_kind", length = 16, updatable = false)
    private com.isc.edrak.ecosystem.AnswerAuthorityService.Kind answerOwedByKind;

    @Column(name = "due_by", updatable = false)
    private LocalDate dueBy;

    @Column(name = "proposed_public_id")
    private String proposedPublicId;

    @Column(name = "proposed_at")
    private Instant proposedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "closed_by")
    private String closedBy;

    @Column(name = "closure_reason")
    private String closureReason;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt;

    @Column(name = "opened_by", nullable = false, updatable = false)
    private String openedBy;

    protected AcquisitionRequest() {
        // JPA
    }

    public AcquisitionRequest(String publicId, String forCycle, Long forCycleVersion, String checkRule,
                              String facetCode, String domainCode, String needed,
                              List<String> acceptableEvidence, String confirmedBy,
                              String answerOwedBy, LocalDate dueBy,
                              String openedBy, Instant openedAt) {
        this(publicId, forCycle, forCycleVersion, checkRule, facetCode, domainCode, needed,
                acceptableEvidence, confirmedBy, answerOwedBy, null, dueBy, openedBy, openedAt);
    }

    /** The same, saying whether the party owing the answer is a person or a capability. */
    public AcquisitionRequest(String publicId, String forCycle, Long forCycleVersion, String checkRule,
                              String facetCode, String domainCode, String needed,
                              List<String> acceptableEvidence, String confirmedBy,
                              String answerOwedBy,
                              com.isc.edrak.ecosystem.AnswerAuthorityService.Kind answerOwedByKind,
                              LocalDate dueBy, String openedBy, Instant openedAt) {
        this.answerOwedByKind = answerOwedByKind;
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.state = AcquisitionState.OPEN;
        this.forCycle = forCycle;
        this.forCycleVersion = forCycleVersion;
        this.checkRule = checkRule;
        this.facetCode = facetCode;
        this.domainCode = domainCode;
        this.needed = needed;
        this.acceptableEvidence = List.copyOf(acceptableEvidence);
        this.confirmedBy = confirmedBy;
        this.answerOwedBy = answerOwedBy;
        this.dueBy = dueBy;
        this.openedBy = openedBy;
        this.openedAt = openedAt;
    }

    /**
     * A proposal cites this request. It does not close it: the proposal is a
     * claim, and a claim becomes true only when an authority says so.
     */
    /**
     * Names the party who owes this answer, if nobody has been named yet.
     *
     * @return true when this request was previously unaddressed and now is not
     */
    boolean addressTo(String function) {
        if (function == null || function.isBlank()
                || (answerOwedBy != null && !answerOwedBy.isBlank())) {
            return false;
        }
        this.answerOwedBy = function;
        return true;
    }

    public void answeredBy(String proposalPublicId, Instant at) {
        answeredBy(proposalPublicId, null, at);
    }

    /**
     * The same, recording whose answer the conduit says it carried back.
     *
     * <p>{@code onAuthorityOf} is an <em>assertion</em>, never evidence.
     * {@link #answerOwedBy} is who EdrakQi asked, from a grant a human made;
     * this is who the carrier says actually answered. EdrakQi cannot verify it
     * — what proves whose words a claim rests on is a citation resolved against
     * a sealed statement, which refuses an agent's own turn. Recording it is
     * still the difference between "Labeeb answered" and "Labeeb says Merchant
     * Operations answered", and a validator should know which they are reading.
     */
    public void answeredBy(String proposalPublicId, String onAuthorityOf, Instant at) {
        this.proposedPublicId = proposalPublicId;
        this.proposedAt = at;
        this.answeredOnAuthorityOf = onAuthorityOf == null || onAuthorityOf.isBlank()
                ? null : onAuthorityOf.trim();
        moveTo(AcquisitionState.PROPOSED);
    }

    private void moveTo(AcquisitionState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalStateException("Acquisition request %s cannot move from %s to %s."
                    .formatted(publicId, state, target));
        }
        this.state = target;
    }

    /** The authority confirmed the proposal that answered this. The one closure by success. */
    public void closedByConfirmation(String by, String proposalPublicId, Instant at) {
        moveTo(AcquisitionState.CLOSED);
        this.closedBy = by;
        this.closedAt = at;
        this.closureReason = "Confirmed as " + proposalPublicId + ".";
    }

    /** How {@link #closedByRecord} begins its reason: what tells the closure apart from a confirmed answer. */
    public static final String CLOSED_BY_RECORD = "Closed with the record: ";

    /**
     * ADR-093 amendment 2: the record already shows the facet covered — by confirmed evidence, whether or not it was
     * this request's answer — so the request closes with the manufacturing task for the same facet. The reason names
     * the task and the covering evidence. Not a confirmation of this request's own answer, if it had one.
     */
    public void closedByRecord(String by, String reason, Instant at) {
        moveTo(AcquisitionState.CLOSED);
        this.closedBy = by;
        this.closedAt = at;
        this.closureReason = CLOSED_BY_RECORD + reason;
    }

    /** Closed because the record showed the facet covered, not because a person confirmed this request's answer. */
    public boolean isClosedByRecord() {
        return state == AcquisitionState.CLOSED && closureReason != null && closureReason.startsWith(CLOSED_BY_RECORD);
    }

    /** The gap closed another way; nobody owes an answer any more. */
    public void withdraw(String by, String reason, Instant at) {
        moveTo(AcquisitionState.WITHDRAWN);
        this.closedBy = by;
        this.closedAt = at;
        this.closureReason = reason;
    }

    public void expire(Instant at) {
        moveTo(AcquisitionState.EXPIRED);
        this.closedAt = at;
        this.closureReason = "Past its due date, unanswered.";
    }

    public UUID getId() { return id; }
    public String getPublicId() { return publicId; }
    public AcquisitionState getState() { return state; }
    public String getForCycle() { return forCycle; }
    public Long getForCycleVersion() { return forCycleVersion; }
    public String getCheckRule() { return checkRule; }
    public String getFacetCode() { return facetCode; }
    public String getDomainCode() { return domainCode; }
    public String getNeeded() { return needed; }
    public List<String> getAcceptableEvidence() { return acceptableEvidence; }
    public String getConfirmedBy() { return confirmedBy; }

    public String getAnswerOwedBy() { return answerOwedBy; }
    public String getAnsweredOnAuthorityOf() { return answeredOnAuthorityOf; }
    public com.isc.edrak.ecosystem.AnswerAuthorityService.Kind getAnswerOwedByKind() { return answerOwedByKind; }
    public LocalDate getDueBy() { return dueBy; }
    public String getProposedPublicId() { return proposedPublicId; }
    public Instant getProposedAt() { return proposedAt; }
    public Instant getClosedAt() { return closedAt; }
    public String getClosedBy() { return closedBy; }
    public String getClosureReason() { return closureReason; }
    public Instant getOpenedAt() { return openedAt; }
    public String getOpenedBy() { return openedBy; }
}
