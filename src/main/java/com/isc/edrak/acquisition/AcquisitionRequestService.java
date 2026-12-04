package com.isc.edrak.acquisition;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * EdrakQi commissioning the enterprise to close a gap (ruling B, 2026-09-16 §5;
 * built 2026-10-02 on its stated default).
 *
 * <h2>The division of labour this serves</h2>
 *
 * <p>Labeeb is the enterprise: knowledge is ingested there, operational data is
 * collected there, its agents face the departments. EdrakQi is the experience
 * manufacturing and governance officer: it builds experiences, holds them to the
 * Constitution, and tells the enterprise what to collect so that every dimension
 * of an experience is covered.
 *
 * <p>The first two were built. The third was not. EdrakQi could already see
 * which of ECD-001's sixteen facets an experience leaves uncovered — the facets
 * are computed from its own records — but a gap only ever reached whichever
 * session happened to touch the object, and was nobody's to close. That is the
 * difference between noticing and commissioning, and it is why the portfolio
 * sits at a handful of facets out of sixteen: nothing ever asked for the rest.
 *
 * <h2>It adds no cognition</h2>
 *
 * <p>Every trigger is a rule over governed state — this facet has no evidence on
 * this experience. Every answer is an ordinary proposal. Every closure is an
 * ordinary confirmation. Nothing here reads meaning, which is why ruling B
 * placed it in Phase 1 rather than behind C1.
 *
 * <h2>An answer never closes its own request</h2>
 *
 * <p>A proposal citing a request moves it to PROPOSED and no further. Only a
 * person with authority, confirming that proposal, reaches CLOSED. EdrakQi
 * commissions, the enterprise supplies, a person decides — and a request that
 * could be closed by its own answer would be a formality rather than a
 * commission.
 */
@Service
public class AcquisitionRequestService {

    private static final Logger log = LoggerFactory.getLogger(AcquisitionRequestService.class);

    static final String ACTION_OPENED = "ACQUISITION_REQUESTED";
    static final String ACTION_ANSWERED = "ACQUISITION_ANSWERED";
    static final String ACTION_CLOSED = "ACQUISITION_CLOSED";
    static final String OBJECT_ACQUISITION = "ACQUISITION_REQUEST";

    /** Which checklist row fired, in the form ruling B named. */
    public static final String CHECK_FACET = "experience-cycle:facet";

    /**
     * What an answer may rest on. DOCUMENT is absent deliberately: reading
     * documents is C1's question and is refused under P1, so a request that
     * invited one would be commissioning work the runtime would then refuse.
     */
    private static final List<String> ACCEPTABLE_EVIDENCE = List.of("CONVERSATION", "RECORD");

    private final AcquisitionRequestRepository repository;
    private final PublicIdSequence publicIds;
    private final AuthorityService authority;
    /**
     * The enterprise, asked who answers. Optional so acquisition does not
     * depend on the ecosystem being present.
     */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.ecosystem.AnswerAuthorityService> answerers;
    private final AuditService audit;
    private final Clock clock;

    public AcquisitionRequestService(AcquisitionRequestRepository repository, PublicIdSequence publicIds,
                                     AuthorityService authority, AuditService audit,
                                     org.springframework.beans.factory.ObjectProvider<
                                             com.isc.edrak.ecosystem.AnswerAuthorityService> answerers,
                                     Clock clock) {
        this.repository = repository;
        this.publicIds = publicIds;
        this.authority = authority;
        this.audit = audit;
        this.answerers = answerers;
        this.clock = clock;
    }

    /**
     * Ask for the evidence one uncovered facet needs.
     *
     * <p>Idempotent by §6.2 materiality: one live request per cycle and check,
     * so a conversation is never asked the same thing twice. Returns the
     * standing request when there already is one.
     *
     * @param facetCode   an ECD-001 facet code
     * @param domainCodes the experience's domains; the first is recorded and all
     *                    are used to find who will confirm what comes back
     */
    @Transactional
    public AcquisitionRequest requestFacet(String forCycle, Long forCycleVersion, String facetCode,
                                           List<String> domainCodes, LocalDate dueBy, CallerIdentity caller) {
        var standing = repository.liveFor(forCycle, CHECK_FACET, facetCode);
        if (!standing.isEmpty()) {
            return standing.getFirst();
        }
        var facet = ExperienceFacets.byCode(facetCode);
        if (facet == null) {
            throw new IllegalArgumentException("No such facet: " + facetCode
                    + ". The facets are ECD-001's and are not invented per request.");
        }
        var domains = domainCodes == null ? List.<String>of() : domainCodes;
        // Who will confirm what comes back, from the authority table rather than
        // from the asker. A request that named its own validator would be
        // choosing its own judge.
        var confirmedBy = authority.owningFunction(domains).orElse(null);
        // Who owes the answer, as against who decides whether it is true.
        //
        // The enterprise is asked FIRST, and a SUPPLY grant is the fallback —
        // the owner's rule of 4 October: the enterprise agent knows who is
        // authorised inside it, and the authority there may be a person or a
        // capability. Measurement the same day said the same thing from the
        // other side: EdrakQi's own register is free text with no registry
        // behind it, has no facet granularity, and reached 14 of 97 standing
        // requests. It is a fact about ISC's organisation, which ISC's own
        // agent holds and EdrakQi cannot verify.
        //
        // The grant is kept rather than replaced because it is a different
        // thing: a deliberate human act recording an obligation, which still
        // stands when the enterprise cannot be reached or has nobody to name.
        var domainCode = domains.isEmpty() ? "*" : domains.getFirst();
        var fromEnterprise = answerers.getIfAvailable() == null ? java.util.Optional
                .<com.isc.edrak.ecosystem.AnswerAuthorityService.AnswerAuthority>empty()
                : answerers.getIfAvailable().whoAnswersFor(domainCode, facet.question(), caller);
        // Asked about the domain this request is FILED under, not about every
        // domain the experience happens to span.
        //
        // answersFor requires one function to cover every domain it is given,
        // which is right for a question about a whole experience and wrong for
        // a question about one facet of one domain. Passing the full list meant
        // a cross-domain cycle could be served only by a function made
        // answerable for all of its domains at once: on 4 October 2026
        // EXP-00000015 was filed under {fmcg-distribution, merchant},
        // MERCHANT_OPERATIONS owed merchant, BUSINESS owed fmcg-distribution,
        // neither owed both, and all twelve of its requests were therefore
        // unaddressable — the same shape as the caption fault, a rule written
        // when an experience had one domain.
        //
        // The request carries exactly one domain code, the enterprise is
        // already consulted with that one code above, and addressIfUnaddressed
        // has always used that one code at delivery. This was the only place
        // asking a different question, and specialists are the point of SUPPLY:
        // whoever owns the domain a facet is filed under owes its answer.
        var answerOwedBy = fromEnterprise.map(a -> a.name())
                .orElseGet(() -> authority.answersFor(List.of(domainCode)).orElse(null));
        var answerOwedByKind = fromEnterprise.map(a -> a.kind()).orElse(null);
        var now = clock.instant();
        var request = repository.save(new AcquisitionRequest(
                publicIds.nextAcquisitionPublicId(), forCycle, forCycleVersion, CHECK_FACET, facetCode,
                domains.isEmpty() ? "*" : domains.getFirst(),
                // The facet's own question, as ECD-001 phrases it: a person can
                // act on "whose pain is this, and in whose words is it on the
                // record?" where they cannot act on "facet pain MISSING".
                facet.question(),
                ACCEPTABLE_EVIDENCE, confirmedBy, answerOwedBy, answerOwedByKind, dueBy,
                caller.subject(), now));

        audit.recordAllowed(caller, ACTION_OPENED, OBJECT_ACQUISITION, request.getId(), request.getPublicId(), null,
                Map.of("forCycle", forCycle, "facet", facetCode, "domains", domains,
                        "confirmedBy", confirmedBy == null ? "" : confirmedBy,
                        "answerOwedBy", answerOwedBy == null ? "" : answerOwedBy,
                        "answerOwedByKind", answerOwedByKind == null ? "" : answerOwedByKind.name(),
                        "answererNamedBy", fromEnterprise.isPresent() ? "the enterprise" : "a supply grant",
                        "needed", facet.question()));
        log.info("Acquisition {} opened: {} needs evidence for facet '{}' ({}), to be confirmed by {}.",
                request.getPublicId(), forCycle, facetCode, facet.title(),
                confirmedBy == null ? "a validator yet to be assigned" : confirmedBy);
        return request;
    }

    /**
     * A proposal cites a request. The request moves to PROPOSED; it does not
     * close, because a proposal is a claim and a claim is not yet true.
     */
    @Transactional
    public void answered(String requestPublicId, String proposalPublicId, CallerIdentity caller) {
        answered(requestPublicId, proposalPublicId, null, caller);
    }

    /**
     * The same, recording whose answer the carrier says this is.
     *
     * <p><strong>This method had no production caller until 4 October 2026.</strong>
     * It was written, documented and tested; both call sites were in its own
     * test. Measured that day on a live instance, driving EdrakQi as Labeeb over
     * its own MCP surface: <strong>97 requests commissioned, 97 still OPEN, zero
     * ever answered.</strong> The ask told the carrier to "cite its id on the
     * proposal that answers it" and no tool had a field to cite it with, so an
     * agent that followed the instruction exactly left the request untouched and
     * still being re-announced as outstanding. The question could be asked and
     * the answer could be signed; the two could never be joined.
     *
     * <p>A request already answered is left alone. Re-citing it would move the
     * record to a second proposal while the first still stands unjudged, and
     * which of two claims a validator is confirming must not depend on arrival
     * order.
     *
     * @param onAuthorityOf the enterprise authority the carrier asserts the
     *                      answer came from — an assertion, never evidence
     */
    @Transactional
    public void answered(String requestPublicId, String proposalPublicId, String onAuthorityOf,
                         CallerIdentity caller) {
        repository.findByPublicId(requestPublicId).ifPresent(request -> {
            if (!request.getState().isLive()) {
                return;
            }
            if (request.getState() == AcquisitionState.PROPOSED) {
                log.info("Acquisition {} is already answered by {}; {} is not recorded against it.",
                        request.getPublicId(), request.getProposedPublicId(), proposalPublicId);
                return;
            }
            request.answeredBy(proposalPublicId, onAuthorityOf, clock.instant());
            audit.recordAllowed(caller, ACTION_ANSWERED, OBJECT_ACQUISITION, request.getId(), request.getPublicId(), null,
                    Map.of("proposal", proposalPublicId, "forCycle", request.getForCycle(),
                            "facet", request.getFacetCode() == null ? "" : request.getFacetCode(),
                            "onAuthorityOf", request.getAnsweredOnAuthorityOf() == null
                                    ? "" : request.getAnsweredOnAuthorityOf()));
            log.info("Acquisition {} answered by {}{}.", request.getPublicId(), proposalPublicId,
                    request.getAnsweredOnAuthorityOf() == null ? ""
                            : " on the authority of " + request.getAnsweredOnAuthorityOf());
        });
    }

    /**
     * What became of a cited request, in a sentence for the carrier (ADR-065).
     *
     * <p>The reply to a proposal used to say nothing about the request it
     * cited, so an answer joined to the wrong experience looked exactly like
     * one joined to the right one. Naming the experience the answer now serves
     * makes the mismatch visible to the agent that can still correct it.
     */
    @Transactional(readOnly = true)
    public String whatBecameOf(String requestPublicId, String proposalPublicId) {
        var request = repository.findByPublicId(requestPublicId).orElse(null);
        if (request == null) {
            return requestPublicId + " names no acquisition request; this claim stands on its own.";
        }
        var about = request.getForCycle() + (request.getFacetCode() == null ? ""
                : " (facet: " + request.getFacetCode() + ")");
        if (proposalPublicId.equals(request.getProposedPublicId())) {
            return requestPublicId + " is now answered by this claim, as evidence for " + about
                    + ". It closes when " + (request.getConfirmedBy() == null ? "a validator"
                    : request.getConfirmedBy()) + " confirms the claim.";
        }
        if (request.getProposedPublicId() != null) {
            return requestPublicId + " was already answered by " + request.getProposedPublicId()
                    + "; this claim stands on its own and is not joined to " + about + ".";
        }
        return requestPublicId + " is " + request.getState().name().toLowerCase(java.util.Locale.ROOT)
                + " and no longer takes answers; this claim stands on its own.";
    }

    /**
     * The authority confirmed the proposal that answered a request. The only
     * closure by success, and the only one an agent can never cause.
     */
    @Transactional
    public void confirmed(String proposalPublicId, CallerIdentity validator) {
        repository.findByProposedPublicIdAndStateIn(proposalPublicId, List.of(AcquisitionState.PROPOSED))
                .ifPresent(request -> {
                    request.closedByConfirmation(validator.subject(), proposalPublicId, clock.instant());
                    audit.recordAllowed(validator, ACTION_CLOSED, OBJECT_ACQUISITION, request.getId(),
                            request.getPublicId(), null,
                            Map.of("by", "confirmed", "proposal", proposalPublicId,
                                    "forCycle", request.getForCycle()));
                    log.info("Acquisition {} closed: {} confirmed {}.",
                            request.getPublicId(), validator.subject(), proposalPublicId);
                });
    }

    /** The gap closed another way; nobody owes an answer any more. */
    @Transactional
    public void withdraw(String requestPublicId, String reason, CallerIdentity caller) {
        repository.findByPublicId(requestPublicId).ifPresent(request -> {
            if (!request.getState().isLive()) {
                return;
            }
            request.withdraw(caller.subject(), reason, clock.instant());
            audit.recordAllowed(caller, ACTION_CLOSED, OBJECT_ACQUISITION, request.getId(), request.getPublicId(), null,
                    Map.of("by", "withdrawn", "reason", reason == null ? "" : reason));
        });
    }

    /** Past due and unanswered: surfaced rather than deleted, so the ask is still visible. */
    @Transactional
    public int expireOverdue() {
        var today = LocalDate.ofInstant(clock.instant(), java.time.ZoneOffset.UTC);
        var expired = 0;
        for (var request : repository.findByStateInOrderByOpenedAtDesc(List.of(AcquisitionState.OPEN))) {
            if (request.getDueBy() != null && request.getDueBy().isBefore(today)) {
                request.expire(clock.instant());
                expired++;
            }
        }
        return expired;
    }

    /**
     * Names the party who owes an answer, for a request that was commissioned
     * before anybody had been made answerable for its domain.
     *
     * <p>{@code answer_owed_by} is write-once: once a party is named the ask
     * does not change meaning later. But null is not a decision — it is a
     * request that reached nobody, and the fifteen standing on staging the hour
     * ADR-050 shipped were all of them. Addressing one when a validator finally
     * grants the obligation is not rewriting the question; it is asking it of
     * somebody for the first time.
     *
     * <p>In its own transaction because the caller may be a session-open event
     * listener running after its own commit.
     *
     * @return the function that owes it, or empty if nobody does yet
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public java.util.Optional<String> addressIfUnaddressed(String publicId) {
        var request = repository.findByPublicId(publicId).orElse(null);
        if (request == null) {
            return java.util.Optional.empty();
        }
        if (request.getAnswerOwedBy() != null && !request.getAnswerOwedBy().isBlank()) {
            return java.util.Optional.of(request.getAnswerOwedBy());
        }
        if (request.getState() != AcquisitionState.OPEN) {
            // A request already answered or closed is history. Addressing it now
            // would say a party owed something that was settled without them.
            return java.util.Optional.empty();
        }
        var owes = authority.answersFor(List.of(request.getDomainCode())).orElse(null);
        if (owes == null || !request.addressTo(owes)) {
            return java.util.Optional.empty();
        }
        repository.save(request);
        log.info("Acquisition {} is now addressed to {}: a SUPPLY grant over '{}' exists where none did "
                        + "when the request was written.",
                request.getPublicId(), owes, request.getDomainCode());
        return java.util.Optional.of(owes);
    }

    /**
     * Stands down every open request commissioned for a cycle that no longer
     * stands.
     *
     * <p>A request is a question EdrakQi asked the enterprise on behalf of one
     * experience. Reject that experience and the question outlives its reason:
     * nobody can answer it, because the thing it was asked for is gone, and
     * nothing closes it, because closing one is a validator's act on an answer
     * that will never come. Worse, it keeps being delivered — the standing
     * notice raised when an enterprise agent opens a conversation reads every
     * OPEN request and never asks whether its cycle is still alive, so a
     * rejected probe would be re-announced to Labeeb on every session open,
     * forever.
     *
     * <p>Measured on staging on 3 October 2026: all 15 open acquisition
     * requests belonged to one smoke artifact, `EXP-00000013`. Rejecting it
     * without this would have orphaned every request the system had.
     *
     * <p>Withdrawn rather than closed, and the distinction is the point:
     * CLOSED means an answer came and an authority confirmed it. These were
     * never answered. The record says what actually happened to them.
     *
     * @return how many stood down
     */
    @Transactional
    public int withdrawForCycle(String forCycle, String reason, CallerIdentity caller) {
        var standing = repository.findByForCycleOrderByOpenedAtDesc(forCycle).stream()
                .filter(request -> request.getState() == AcquisitionState.OPEN)
                .toList();
        standing.forEach(request -> withdraw(request.getPublicId(), reason, caller));
        if (!standing.isEmpty()) {
            log.info("Stood down {} open acquisition request(s) for {}: {}",
                    standing.size(), forCycle, reason);
        }
        return standing.size();
    }

    /**
     * ADR-093 amendment 2: the two gap registers close together. The record shows the facet of this experience covered
     * — the manufacturing task for it is done, or an administrator's reconciliation read it so — and every OPEN or
     * PROPOSED request for that facet closes (CLOSED), with the reason given, audited. The caller has already read the
     * record: this never decides the facet is covered.
     *
     * @return the requests closed
     */
    @Transactional
    public List<AcquisitionRequest> closeCoveredByRecord(String forCycle, String facetCode, String reason,
                                                         CallerIdentity caller) {
        if (forCycle == null || facetCode == null) {
            return List.of();
        }
        var closed = new java.util.ArrayList<AcquisitionRequest>();
        for (var request : repository.findByForCycleOrderByOpenedAtDesc(forCycle)) {
            if (!request.getState().isLive() || !facetCode.equals(request.getFacetCode())) {
                continue;
            }
            var was = request.getState();
            request.closedByRecord(caller.subject(), reason, clock.instant());
            audit.recordAllowed(caller, ACTION_CLOSED, OBJECT_ACQUISITION, request.getId(), request.getPublicId(), null,
                    Map.of("by", "record", "was", was.name(), "forCycle", forCycle, "facet", facetCode,
                            "reason", reason));
            closed.add(request);
        }
        if (!closed.isEmpty()) {
            log.info("Closed {} acquisition request(s) for {} {}: the record shows it covered.", closed.size(),
                    forCycle, facetCode);
        }
        return closed;
    }

    @Transactional(readOnly = true)
    public List<AcquisitionRequest> live() {
        return repository.findByStateInOrderByOpenedAtDesc(List.of(AcquisitionState.OPEN, AcquisitionState.PROPOSED));
    }

    @Transactional(readOnly = true)
    public List<AcquisitionRequest> forCycle(String forCycle) {
        return repository.findByForCycleOrderByOpenedAtDesc(forCycle);
    }

    @Transactional(readOnly = true)
    public long countOpen() {
        return repository.countByState(AcquisitionState.OPEN);
    }
}
