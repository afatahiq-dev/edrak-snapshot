package com.isc.edrak.api;

import com.isc.edrak.common.Classification;
import com.isc.edrak.pain.PainContests;
import com.isc.edrak.pain.PainEvidence;
import com.isc.edrak.pain.PainMerge;
import com.isc.edrak.pain.PainOrigin;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainRelationship;
import com.isc.edrak.pain.PainRelationshipConfirmation;
import com.isc.edrak.pain.PainRelationshipConfirmationRepository;
import com.isc.edrak.pain.PainVersion;
import com.isc.edrak.pain.ProposePainCommand;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Pain register over HTTP (ADR-046 amendment 1, "REST contract").
 *
 * <p>Thin on purpose: every rule — the area's authority, agents refused,
 * clearance answering 404, reads audited — is the register's, so the
 * conversation tools that call it directly keep the same rules.
 */
@RestController
@RequestMapping("/api/v1/pains")
public class PainController {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private final PainRegister register;
    private final com.isc.edrak.pain.PainSurvivors survivors;
    private final PainRelationshipConfirmationRepository confirmations;
    private final CallerIdentityResolver callerResolver;
    private final com.isc.edrak.pain.PainObservations observations;
    private final com.isc.edrak.pain.PainHelixWeights weights;
    private final PainContests contests;

    public PainController(PainRegister register, com.isc.edrak.pain.PainSurvivors survivors,
                          PainRelationshipConfirmationRepository confirmations,
                          CallerIdentityResolver callerResolver, com.isc.edrak.pain.PainObservations observations,
                          com.isc.edrak.pain.PainHelixWeights weights, PainContests contests) {
        this.weights = weights;
        this.contests = contests;
        this.observations = observations;
        this.register = register;
        this.survivors = survivors;
        this.confirmations = confirmations;
        this.callerResolver = callerResolver;
    }

    /**
     * Confirmed pains (default) by area then statement, or the proposals the
     * caller could decide ({@code state=PROPOSED}, oldest first). Lexical,
     * never by similarity (ruling M(c)).
     */
    @GetMapping
    public List<PainResponse> list(@RequestParam(name = "area", required = false) List<String> areas,
                                   @RequestParam(name = "state", required = false) String state,
                                   @RequestParam(name = "limit", required = false) Integer limit,
                                   @RequestParam(name = "order", required = false) String order,
                                   @RequestParam(name = "offset", required = false) Long offset,
                                   @RequestParam(name = "by", required = false) String by,
                                   @RequestParam(name = "q", required = false) String q) {
        var max = limit == null ? DEFAULT_LIMIT : limit;
        if (max < 1 || max > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and %d.".formatted(MAX_LIMIT));
        }
        if (order != null || offset != null || by != null || q != null) {
            // Paged, newest first or by area, searched, by who confirmed it; every proposal the reader may read
            // (25 November 2026). Without these the listing is as it always was.
            if (offset != null && offset < 0) {
                throw new IllegalArgumentException("offset must be 0 or more.");
            }
            var caller = callerResolver.current();
            return respond(listings.getObject().page(new com.isc.edrak.pain.PainListings.Listing(state, areas, order,
                    by, q, max, offset == null ? 0 : offset), caller));
        }
        var wanted = state == null || state.isBlank() ? "CONFIRMED" : state.strip().toUpperCase(Locale.ROOT);
        var caller = callerResolver.current();
        return switch (wanted) {
            case "CONFIRMED" -> respond(register.listConfirmed(areas, max, caller));
            case "PROPOSED" -> {
                var normalized = areas == null ? List.<String>of()
                        : areas.stream().map(a -> a.strip().toLowerCase(Locale.ROOT)).toList();
                yield respond(register.listForReview(caller).stream()
                        .filter(v -> normalized.isEmpty() || normalized.contains(v.getAreaCode()))
                        .limit(max).toList());
            }
            default -> throw new IllegalArgumentException("state is CONFIRMED or PROPOSED, not " + state + ".");
        };
    }

    /** How many pains a paged listing holds in all ({@code state}, {@code area}, {@code by}, {@code q} as for it). */
    @GetMapping("/count")
    public java.util.Map<String, Long> count(@RequestParam(name = "area", required = false) List<String> areas,
                                             @RequestParam(name = "state", required = false) String state,
                                             @RequestParam(name = "by", required = false) String by,
                                             @RequestParam(name = "q", required = false) String q) {
        return java.util.Map.of("total", listings.getObject().count(new com.isc.edrak.pain.PainListings.Listing(
                state, areas, null, by, q, 1, 0), callerResolver.current()));
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainListings> listings;

    @org.springframework.beans.factory.annotation.Autowired
    void setListings(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainListings> listings) {
        this.listings = listings;
    }

    @GetMapping("/{ref}")
    public PainDetailResponse get(@PathVariable String ref) {
        var caller = callerResolver.current();
        var current = register.require(ref, caller);
        var listed = register.versions(ref, caller);
        var confirmed = confirmationsOf(java.util.stream.Stream.concat(listed.stream(), java.util.stream.Stream.of(current)).toList());
        var versions = listed.stream().map(v -> PainVersionResponse.from(v, confirmed.get(v.getId()))).toList();
        // The end of the merge chain, and only when the caller may read it.
        var mergedInto = current.getPain().isMerged()
                ? survivors.visibleSurvivorOf(current.getPain().getPublicId(), caller).orElse(null)
                : null;
        // ADR-090: Helix's weighing, what the world says, what was built to solve it and its rank — advice at 0.5.
        var painRef = current.getPain().getPublicId();
        // ADR-090 amendment 2: whether it stands contested, and a person's ruling on whether it is core.
        return PainDetailResponse.from(current, versions, mergedInto, observations.observedBy(painRef),
                weights.of(List.of(painRef)).get(painRef), weights.ranks(List.of(painRef)).get(painRef),
                contests.summariesOf(List.of(painRef)).getOrDefault(painRef, PainContests.Summary.NONE),
                contests.rulingOf(painRef).map(PainCoreRulingResponse::from).orElse(null),
                testimonyOf(current.getOriginRef(), caller), confirmed.get(current.getId()));
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.attribution.SessionAttributions> attributions;
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainConfirmations> painConfirmations;

    @org.springframework.beans.factory.annotation.Autowired
    void setPainConfirmations(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainConfirmations> painConfirmations) {
        this.painConfirmations = painConfirmations;
    }

    /** ADR-103 amendment 2: who confirmed each version, on what authority; empty when it cannot be read. */
    private java.util.Map<java.util.UUID, com.isc.edrak.pain.PainConfirmations.Confirmation> confirmationsOf(
            List<PainVersion> versions) {
        var reader = painConfirmations == null ? null : painConfirmations.getIfAvailable();
        return reader == null ? java.util.Map.of()
                : reader.of(versions.stream().map(PainVersion::getId).toList());
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setAttributions(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.attribution.SessionAttributions> attributions) {
        this.attributions = attributions;
    }

    /** The attribution of the business agent's session a pain was proposed in (ADR-097); never who, to an agent. */
    private com.isc.edrak.session.attribution.SessionAttribution testimonyOf(String originRef,
                                                                            com.isc.edrak.security.CallerIdentity caller) {
        var register = attributions == null ? null : attributions.getIfAvailable();
        if (register == null || originRef == null || !originRef.strip().toUpperCase(Locale.ROOT).startsWith("SES-")) {
            return null;
        }
        var a = register.of(originRef.strip().toUpperCase(Locale.ROOT));
        return a == null ? null : caller.isAgent() ? a.forAgent() : a;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PainResponse propose(@RequestBody ProposePainRequest request) {
        return respond(register.propose(request.toCommand(), personOnly(callerResolver.current())));
    }

    /**
     * C-08: a person proposes here in their own words. An agent brings a pain through edrak.propose_pain (and revises
     * it through edrak.revise_pain), where the statement must be found word for word in what the person said; posting
     * it here would skip that.
     */
    private static com.isc.edrak.security.CallerIdentity personOnly(com.isc.edrak.security.CallerIdentity caller) {
        if (caller.isAgent()) {
            throw new com.isc.edrak.governance.NotAuthorizedException("An agent brings a pain through "
                    + "edrak.propose_pain (a revision through edrak.revise_pain), where the person's words are "
                    + "checked against what they said; this endpoint is a person's own proposal.");
        }
        return caller;
    }

    @PostMapping("/{ref}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public PainResponse proposeNewVersion(@PathVariable String ref, @RequestBody ProposePainRequest request) {
        return respond(register.proposeNewVersion(ref, request.toCommand(), personOnly(callerResolver.current())));
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainRevisions> revisions;

    @org.springframework.beans.factory.annotation.Autowired
    void setRevisions(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainRevisions> revisions) {
        this.revisions = revisions;
    }

    /**
     * Every version of the pain — with its kind (REVISION, REFINEMENT) and cause (the session, the turn, the move
     * answered, what caused it) when an answer produced it — and every reaffirmation, in the order recorded
     * (ADR-100 part B). People only.
     */
    @GetMapping("/{ref}/history")
    public com.isc.edrak.pain.PainRevisions.History history(@PathVariable String ref) {
        return revisions.getObject().history(ref, callerResolver.current());
    }

    @PostMapping("/{ref}/versions/{version}/confirm")
    public PainResponse confirm(@PathVariable String ref, @PathVariable long version,
                                @RequestBody(required = false) PainReasonRequest request) {
        var reason = request == null ? null : request.reason();
        return respond(register.confirm(ref, version, reason, callerResolver.current()));
    }

    @PostMapping("/{ref}/versions/{version}/reject")
    public PainResponse reject(@PathVariable String ref, @PathVariable long version,
                               @Valid @RequestBody PainRequiredReasonRequest request) {
        return respond(register.reject(ref, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{ref}/archive")
    public PainResponse archive(@PathVariable String ref, @Valid @RequestBody PainRequiredReasonRequest request) {
        return respond(register.archive(ref, request.reason(), callerResolver.current()));
    }

    // ---- contests and the core ruling (ADR-090 amendment 2) ---------------------

    /** Every contest of the pain, open first: each side's position, Helix's or the person's, and the answer. */
    @GetMapping("/{ref}/contests")
    public List<PainContestResponse> contests(@PathVariable String ref) {
        return contests.of(ref, callerResolver.current()).stream().map(PainContestResponse::from).toList();
    }

    /** A person (a peer or an expert; never an agent) contests the confirmed pain, with the references it rests on. */
    @PostMapping("/{ref}/contests")
    @ResponseStatus(HttpStatus.CREATED)
    public PainContestResponse contest(@PathVariable String ref, @Valid @RequestBody PainContestRequest request) {
        return PainContestResponse.from(contests.raise(ref, request.reason(), request.evidence(),
                callerResolver.current()));
    }

    /**
     * The pain's expert answers the contest (ADR-090 amendment 3): AGREE (the challenge is right) or DISAGREE (the pain
     * stands), why, and the references it rests on. The expert is a live named area expert of the pain's area or, where
     * it has none, the person who confirmed the contested version; never an agent, never the raiser. May be amended by
     * the same expert until the contest is decided.
     */
    @PostMapping("/{ref}/contests/{contest}/respond")
    public PainContestResponse respond(@PathVariable String ref, @PathVariable String contest,
                                       @Valid @RequestBody PainContestRespondRequest request) {
        return PainContestResponse.from(contests.respond(ref, contest, request.position(), request.response(),
                request.evidence(), callerResolver.current()));
    }

    /**
     * A second person decides the contest (ADR-090 amendment 3): UPHELD (the pain stands) or OVERTURNED (the contest
     * wins; the pain is changed only through the ordinary path), with the rationale. edrak.validate and confirming
     * authority over the area; not the responder, the raiser or the contested version's proposer (their own agent
     * included). After the expert's response, or 14 days without one (409 RESPONSE_REQUIRED before then).
     */
    @PostMapping("/{ref}/contests/{contest}/decide")
    public PainContestResponse decide(@PathVariable String ref, @PathVariable String contest,
                                      @Valid @RequestBody PainContestDecisionRequest request) {
        return PainContestResponse.from(contests.decide(ref, contest, request.outcome(), request.rationale(),
                callerResolver.current()));
    }

    /**
     * Deprecated (ADR-090 amendment 3): amendment 2's single act, the answer and the decision in one. Refused with 409
     * TWO_ACTS_REQUIRED while {@code edrak.pain.contest.peer-required} is true (the default): use respond, then decide.
     * With it false: a person with confirming authority over the pain's area, who did not raise it, answers the
     * contest UPHELD or OVERTURNED.
     */
    @Deprecated
    @PostMapping("/{ref}/contests/{contest}/resolve")
    public PainContestResponse resolve(@PathVariable String ref, @PathVariable String contest,
                                       @Valid @RequestBody PainContestResolutionRequest request) {
        return PainContestResponse.from(contests.resolve(ref, contest, request.outcome(), request.resolution(),
                callerResolver.current()));
    }

    /** The person who raised the contest takes it back. */
    @PostMapping("/{ref}/contests/{contest}/withdraw")
    public PainContestResponse withdraw(@PathVariable String ref, @PathVariable String contest,
                                        @Valid @RequestBody PainRequiredReasonRequest request) {
        return PainContestResponse.from(contests.withdraw(ref, contest, request.reason(), callerResolver.current()));
    }

    /**
     * A person with confirming authority over the pain's area rules it core or not core. Read before Helix's view
     * wherever EdrakQi chooses the core pain; supersedes any earlier ruling on the pain.
     */
    @PostMapping("/{ref}/core")
    public PainCoreRulingResponse rule(@PathVariable String ref, @Valid @RequestBody PainCoreRulingRequest request) {
        return PainCoreRulingResponse.from(contests.rule(ref, request.core(), request.reason(),
                callerResolver.current()));
    }

    /** Each version with how its pain stands contested and ruled, read for all of them at once. */
    private List<PainResponse> respond(List<PainVersion> listed) {
        var refs = listed.stream().map(v -> v.getPain().getPublicId()).distinct().toList();
        var summaries = contests.summariesOf(refs);
        var rulings = contests.rulingsOf(refs);
        var confirmed = confirmationsOf(listed);
        return listed.stream().map(v -> {
            var ref = v.getPain().getPublicId();
            var ruling = rulings.get(ref);
            return PainResponse.from(v, null, summaries.getOrDefault(ref, PainContests.Summary.NONE),
                    ruling == null ? null : PainCoreRulingResponse.from(ruling), confirmed.get(v.getId()));
        }).toList();
    }

    private PainResponse respond(PainVersion v) {
        return respond(List.of(v)).getFirst();
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.ObservationSplits> splits;

    @org.springframework.beans.factory.annotation.Autowired
    void setSplits(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.ObservationSplits> splits) {
        this.splits = splits;
    }

    /** C-09: the statements a similarity score joined to this pain, which a person may split out. */
    @GetMapping("/{ref}/matched")
    public List<com.isc.edrak.pain.ObservationSplits.Matched> matched(@PathVariable String ref) {
        return splits.getObject().matched(ref, callerResolver.current());
    }

    public record SplitRequest(@NotBlank String reason) {
    }

    /** C-09: a person decides these words are not this pain; they become a pain of their own, PROPOSED. */
    @PostMapping("/{ref}/observations/{observation}/split")
    @ResponseStatus(HttpStatus.CREATED)
    public com.isc.edrak.pain.ObservationSplits.Split split(@PathVariable String ref,
                                                          @PathVariable java.util.UUID observation,
                                                          @Valid @RequestBody SplitRequest request) {
        return splits.getObject().split(ref, observation, request.reason(), callerResolver.current());
    }

    @PostMapping("/{ref}/merge")
    public PainMergeResponse merge(@PathVariable String ref, @Valid @RequestBody PainMergeRequest request) {
        return PainMergeResponse.from(register.merge(ref, request.into(), request.reason(), callerResolver.current()));
    }

    @GetMapping("/{ref}/relationships")
    public List<PainRelationshipResponse> relationships(@PathVariable String ref) {
        return register.relationshipsOfPain(ref, callerResolver.current()).stream()
                .map(edge -> PainRelationshipResponse.from(edge, confirmations)).toList();
    }

    // ---- shapes -------------------------------------------------------------------

    /** Null for a person's words; 0.5 for an external agent's suggestion, proposed or adopted. */
    static Double confidenceOf(PainVersion v) {
        return v.getConfidence() == null ? null : v.getConfidence().doubleValue();
    }

    public record PainEvidenceRequest(List<String> quotes, List<String> fragmentIds) {
    }

    public record ProposePainRequest(String statement, String statementLanguage, String areaCode,
                                     List<String> personaCodes, String feltBy, Classification classification,
                                     PainOrigin origin, String originRef, PainEvidenceRequest evidence) {

        ProposePainCommand toCommand() {
            return new ProposePainCommand(statement, statementLanguage, areaCode, personaCodes, feltBy,
                    classification, origin, originRef,
                    evidence == null ? PainEvidence.NONE : new PainEvidence(evidence.quotes(), evidence.fragmentIds()));
        }
    }

    /** A reason that may be left out (confirming). */
    public record PainReasonRequest(String reason) {
    }

    /** A reason that may not (rejecting, archiving). */
    public record PainRequiredReasonRequest(@NotBlank String reason) {
    }

    public record PainMergeRequest(@NotBlank String into, @NotBlank String reason) {
    }

    /** A person's contest: why, in their words, and the references it rests on (ENR-, SES-, KN-, a URL …). */
    public record PainContestRequest(@NotBlank String reason, List<String> evidence) {
    }

    /** UPHELD or OVERTURNED, and the answer, on the record. */
    public record PainContestResolutionRequest(@NotBlank String outcome, @NotBlank String resolution) {
    }

    /** The expert's answer: AGREE or DISAGREE, why, and the references it rests on. */
    public record PainContestRespondRequest(@NotBlank String position, @NotBlank String response,
                                            List<String> evidence) {
    }

    /** The second person's decision: UPHELD or OVERTURNED, and why, on the record. */
    public record PainContestDecisionRequest(@NotBlank String outcome, @NotBlank String rationale) {
    }

    public record PainCoreRulingRequest(boolean core, @NotBlank String reason) {
    }

    /**
     * One contest of a pain, with its three positions side by side (ADR-090 amendment 3): the raiser's (Helix's
     * weighing, said from its fields, or a person's words, with its references), the expert's response and the second
     * person's decision. {@code state} is as shown: OPEN, RESPONDED, AWAITING_PEER (answered, and nobody else known
     * holds authority over the area), UPHELD, OVERTURNED or WITHDRAWN. {@code resolvedBy}/{@code resolution} name who
     * closed it and in what words (the decider, the withdrawer, or amendment 2's single act). {@code standing} says,
     * while it stands, who may answer it and until when, how many second persons could decide it, what it waits for,
     * and which acts are the reader's.
     */
    public record PainContestResponse(String publicId, String pain, long painVersion, String areaCode, String source,
                                      String raisedBy, String raisedByFunction, String enrichmentRef, String reason,
                                      List<String> evidence, String state, String resolvedBy,
                                      String resolvedByFunction, Instant resolvedAt, String resolution,
                                      Instant openedAt, PainContestExpertResponse response,
                                      PainContestDecisionResponse decision, PainContestStandingResponse standing) {

        static PainContestResponse from(PainContests.Contest c) {
            var r = c.response();
            var d = c.decision();
            var s = c.standing();
            return new PainContestResponse(c.ref(), c.painRef(), c.painVersion(), c.areaCode(), c.source(),
                    c.raisedBy(), c.raisedByFunction(), c.enrichmentRef(), c.reason(), c.evidence(), c.state(),
                    c.resolvedBy(), c.resolvedByFunction(), c.resolvedAt(), c.resolution(), c.openedAt(),
                    r == null ? null : new PainContestExpertResponse(r.position(), r.text(), r.evidence(), r.by(),
                            r.byFunction(), r.at()),
                    d == null ? null : new PainContestDecisionResponse(d.outcome(), d.rationale(), d.by(),
                            d.byFunction(), d.at(), d.withoutResponse()),
                    new PainContestStandingResponse(s.expertSource(), s.experts(), s.respondBy(), s.peers(),
                            s.waitingFor(), s.mayRespond(), s.mayDecide(), s.mayResolve()));
        }
    }

    /** The expert's answer: AGREE (the challenge is right) or DISAGREE (the pain stands), why, and on what. */
    public record PainContestExpertResponse(String position, String response, List<String> evidence,
                                            String respondedBy, String respondedByFunction, Instant respondedAt) {
    }

    /** The second person's decision and rationale; {@code withoutResponse}: taken after 14 days with no answer. */
    public record PainContestDecisionResponse(String outcome, String rationale, String decidedBy,
                                              String decidedByFunction, Instant decidedAt, boolean withoutResponse) {
    }

    /**
     * Where a standing contest waits: who may answer it ({@code experts}: AREA_EXPERT, the area's named experts, or
     * CONFIRMER, the person who confirmed the version), until when, how many second persons known could decide it,
     * what it waits for in words ("no second person holds authority over …" when none), and which acts are the
     * reader's. Empty for a closed contest.
     */
    public record PainContestStandingResponse(String expertSource, List<String> experts, Instant respondBy, int peers,
                                              String waitingFor, boolean mayRespond, boolean mayDecide,
                                              boolean mayResolve) {
    }

    /** How a pain stands contested: its OPEN contests and how many were answered or withdrawn. */
    public record PainContestsSummaryResponse(int open, int closed, List<String> openRefs) {

        static PainContestsSummaryResponse from(PainContests.Summary s) {
            return new PainContestsSummaryResponse(s.open().size(), s.closed(), s.open());
        }
    }

    /** A person's live ruling that the pain is, or is not, core. */
    public record PainCoreRulingResponse(String publicId, boolean core, String reason, long painVersion,
                                         String ruledBy, String ruledByFunction, Instant ruledAt, String basis) {

        static PainCoreRulingResponse from(PainContests.CoreRuling r) {
            return new PainCoreRulingResponse(r.ref(), r.core(), r.reason(), r.painVersion(), r.ruledBy(),
                    r.ruledByFunction(), r.ruledAt(), r.basis());
        }
    }

    public record PainRepointedResponse(String from, String to) {
    }

    public record PainMergeResponse(String from, String into, List<PainRepointedResponse> repointed,
                                    List<String> archivedOnly) {

        static PainMergeResponse from(PainMerge merge) {
            return new PainMergeResponse(merge.fromPublicId(), merge.intoPublicId(),
                    merge.repointed().stream().map(r -> new PainRepointedResponse(r.from(), r.to())).toList(),
                    merge.archivedOnly());
        }
    }

    public record PainResponse(String publicId, long version, String state, String statement,
                               String statementLanguage, String areaCode, List<String> personaCodes,
                               String feltBy, String classification, String origin, String originRef,
                               Double confidence, Long supersedesVersion, String proposedBy, Instant proposedAt,
                               String validatedBy, Instant validatedAt, String rejectionReason,
                               String contentHash, Instant archivedAt, String mergedInto,
                               com.isc.edrak.withdrawal.Withdrawal withdrawal, boolean contested,
                               PainContestsSummaryResponse contests, PainCoreRulingResponse coreRuling,
                               String validatedByFunction, String confirmationBasis) {

        /**
         * {@code mergedInto} of a merged one is the detail route's, because it depends on what the caller may read;
         * the acts and listings only ever answer with a live pain. {@code contested}: an OPEN contest stands on it
         * (ADR-090 amendment 2).
         */
        static PainResponse from(PainVersion v, String mergedInto, PainContests.Summary contests,
                                 PainCoreRulingResponse coreRuling,
                                 com.isc.edrak.pain.PainConfirmations.Confirmation confirmation) {
            var pain = v.getPain();
            var summary = contests == null ? PainContests.Summary.NONE : contests;
            return new PainResponse(pain.getPublicId(), v.getVersion(), v.getState().name(), v.getStatement(),
                    v.getStatementLanguage(), v.getAreaCode(), v.getPersonaCodes(), v.getFeltBy(),
                    v.getClassification().name(), v.getOrigin().name(), v.getOriginRef(),
                    confidenceOf(v), v.getSupersedesVersion(), v.getProposedBy(), v.getProposedAt(), v.getValidatedBy(),
                    v.getValidatedAt(), v.getRejectionReason(), v.getContentHash(), pain.getArchivedAt(),
                    mergedInto, v.getWithdrawal(), summary.contested(), PainContestsSummaryResponse.from(summary),
                    coreRuling, confirmation == null ? null : confirmation.function(),
                    confirmation == null ? null : confirmation.basis());
        }
    }

    public record PainVersionResponse(long version, String state, String statement, String statementLanguage,
                                      String areaCode, List<String> personaCodes, String feltBy,
                                      String classification, String origin, String originRef,
                                      Double confidence, Long supersedesVersion, String proposedBy, Instant proposedAt,
                                      String validatedBy, Instant validatedAt, String rejectionReason,
                                      String contentHash, com.isc.edrak.withdrawal.Withdrawal withdrawal,
                                      String validatedByFunction, String confirmationBasis) {

        static PainVersionResponse from(PainVersion v, com.isc.edrak.pain.PainConfirmations.Confirmation confirmation) {
            return new PainVersionResponse(v.getVersion(), v.getState().name(), v.getStatement(),
                    v.getStatementLanguage(), v.getAreaCode(), v.getPersonaCodes(), v.getFeltBy(),
                    v.getClassification().name(), v.getOrigin().name(), v.getOriginRef(),
                    confidenceOf(v), v.getSupersedesVersion(), v.getProposedBy(), v.getProposedAt(), v.getValidatedBy(),
                    v.getValidatedAt(), v.getRejectionReason(), v.getContentHash(), v.getWithdrawal(),
                    confirmation == null ? null : confirmation.function(),
                    confirmation == null ? null : confirmation.basis());
        }
    }

    /** {@link PainResponse} plus every version the caller may read, newest first. */
    public record PainDetailResponse(String publicId, long version, String state, String statement,
                                     String statementLanguage, String areaCode, List<String> personaCodes,
                                     String feltBy, String classification, String origin, String originRef,
                                     Double confidence, Long supersedesVersion, String proposedBy, Instant proposedAt,
                                     String validatedBy, Instant validatedAt, String rejectionReason,
                                     String contentHash, Instant archivedAt, String mergedInto,
                                     List<PainVersionResponse> versions, PainObservedResponse observed,
                                     com.isc.edrak.withdrawal.Withdrawal withdrawal,
                                     com.isc.edrak.pain.PainHelixWeights.Helix helix,
                                     com.isc.edrak.pain.PainHelixWeights.Rank helixRank, boolean contested,
                                     PainContestsSummaryResponse contests, PainCoreRulingResponse coreRuling,
                                     com.isc.edrak.session.attribution.SessionAttribution testimony,
                                     String validatedByFunction, String confirmationBasis) {

        /**
         * {@code testimony}: whose testimony the business agent's session it was proposed in is (ADR-097), so a
         * reviewer sees "testimony not attributed"; null when its origin is not a business agent's session.
         */
        static PainDetailResponse from(PainVersion v, List<PainVersionResponse> versions, String mergedInto,
                                       com.isc.edrak.pain.PainObservations.Count observed,
                                       com.isc.edrak.pain.PainHelixWeights.Helix helix,
                                       com.isc.edrak.pain.PainHelixWeights.Rank rank, PainContests.Summary contests,
                                       PainCoreRulingResponse coreRuling,
                                       com.isc.edrak.session.attribution.SessionAttribution testimony,
                                       com.isc.edrak.pain.PainConfirmations.Confirmation confirmation) {
            var p = PainResponse.from(v, mergedInto, contests, coreRuling, confirmation);
            return new PainDetailResponse(p.publicId(), p.version(), p.state(), p.statement(),
                    p.statementLanguage(), p.areaCode(), p.personaCodes(), p.feltBy(), p.classification(),
                    p.origin(), p.originRef(), p.confidence(), p.supersedesVersion(), p.proposedBy(), p.proposedAt(),
                    p.validatedBy(), p.validatedAt(), p.rejectionReason(), p.contentHash(), p.archivedAt(),
                    p.mergedInto(), versions, new PainObservedResponse(observed.persons(), observed.observations()),
                    p.withdrawal(), helix, rank, p.contested(), p.contests(), p.coreRuling(), testimony,
                    p.validatedByFunction(), p.confirmationBasis());
        }
    }

    /**
     * Who the pain was brought from (ADR-072): distinct persons an agent observed with it, pains merged into it
     * included, and how many times. Never who they are.
     */
    public record PainObservedResponse(int persons, int observations) {
    }

    public record PainRelationshipEvidenceResponse(String quote, String speakerFunction, List<String> sourceRefs) {
    }

    public record PainRelationshipConfirmationResponse(String areaCode, String confirmedBy, Instant confirmedAt,
                                                       String reason) {

        static PainRelationshipConfirmationResponse from(PainRelationshipConfirmation c) {
            return new PainRelationshipConfirmationResponse(c.getAreaCode(), c.getConfirmedBy(),
                    c.getConfirmedAt(), c.getReason());
        }
    }

    public record PainRelationshipResponse(String publicId, String ontologyId, int ontologyVersion,
                                           String relationType, String direction, String pain, String experience,
                                           String experienceCode, String state, String provenance,
                                           PainRelationshipEvidenceResponse evidence,
                                           List<String> affectedAreaCodes,
                                           List<PainRelationshipConfirmationResponse> confirmations,
                                           List<String> awaitingAreas, String origin, String originRef,
                                           String proposedBy, Instant proposedAt, Instant confirmedAt,
                                           String rejectionReason, String repointedFrom,
                                           String confirmationBasis, String confirmationRef, String unlinkedBy,
                                           Instant unlinkedAt) {

        /**
         * The confirmations are read straight from their repository: the edge
         * itself was already read, and audited, through the register.
         */
        static PainRelationshipResponse from(PainRelationship edge,
                                             PainRelationshipConfirmationRepository confirmations) {
            var rows = confirmations.findByRelationshipIdOrderByConfirmedAtAsc(edge.getId()).stream()
                    .map(PainRelationshipConfirmationResponse::from).toList();
            var confirmedAreas = rows.stream().map(PainRelationshipConfirmationResponse::areaCode).toList();
            var awaiting = new ArrayList<String>();
            if (edge.getState() == com.isc.edrak.pain.PainRelationshipState.PROPOSED) {
                edge.getAffectedAreaCodes().stream().filter(a -> !confirmedAreas.contains(a)).forEach(awaiting::add);
            }
            Map<String, Object> ev = edge.getEvidence();
            var refs = ev.get("sourceRefs") instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList() : List.<String>of();
            return new PainRelationshipResponse(edge.getPublicId(), edge.getOntologyId(), edge.getOntologyVersion(),
                    edge.getRelationType().name(), edge.getRelationType().direction().name(),
                    edge.getPain().getPublicId(), edge.getExperience().getPublicId(), edge.getExperience().getCode(),
                    edge.getState().name(), edge.getProvenance().name(),
                    new PainRelationshipEvidenceResponse(stringOrNull(ev.get("quote")),
                            stringOrNull(ev.get("speakerFunction")), refs),
                    edge.getAffectedAreaCodes(), rows, List.copyOf(awaiting), edge.getOrigin().name(),
                    edge.getOriginRef(), edge.getProposedBy(), edge.getProposedAt(), edge.getConfirmedAt(),
                    edge.getRejectionReason(),
                    edge.getRepointedFrom() == null ? null : edge.getRepointedFrom().getPublicId(),
                    edge.getConfirmationBasis(), edge.getConfirmationRef(), edge.getUnlinkedBy(),
                    edge.getUnlinkedAt());
        }

        private static String stringOrNull(Object o) {
            return o == null ? null : String.valueOf(o);
        }
    }
}
