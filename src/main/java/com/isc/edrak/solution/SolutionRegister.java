package com.isc.edrak.solution;

import com.isc.edrak.common.ContentHash;
import com.isc.edrak.common.ExternalSuggestion;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.common.PublicIds;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.References;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainRepository;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.provenance.ObjectSourceRef;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.withdrawal.ProposalKind;
import com.isc.edrak.withdrawal.Supersedes;
import com.isc.edrak.withdrawal.Withdrawals;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.transaction.BusinessServiceRepository;
import com.isc.edrak.transaction.TransactionPatternRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The solution register: the one place solutions are written and read
 * (ADR-071, serving ADR-069).
 *
 * <p>The contract, which is ADR-070's applied to a solution:
 * <ul>
 *   <li><strong>Identity.</strong> A solution is its pain plus its title in the
 *       citation matcher's normal form. Proposing finds the live solution
 *       holding that identity before minting another; concurrent proposals of
 *       one identity serialise on an advisory lock. The same content proposed
 *       again returns what stands; different content becomes the next version
 *       when nothing is pending, and is refused while a wording waits for a
 *       person (one pending wording per solution).</li>
 *   <li><strong>The pain is the anchor.</strong> The {@code PAIN-} must be on
 *       the record, live, not merged away, and readable by the caller; its area
 *       is the solution's area (whose authority decides) and its
 *       classification the solution's floor.</li>
 *   <li><strong>The person's words.</strong> From an agent, the session is
 *       required, it must be the agent's own, at least one quote is required,
 *       and every quote must be found word for word (at least three words,
 *       after {@link CitationService#normalise}) in a person's statement turn
 *       of it: the rule {@code edrak.propose_pain} applies. Quotes are cited as
 *       well, so the seal binds them to the statement they came from.</li>
 *   <li><strong>References.</strong> The {@code EXP-} (by id or code), every
 *       {@code SVC-} and every {@code TXP-} must exist and be live; an unknown
 *       one refuses the whole proposal before anything is written.</li>
 *   <li><strong>Governance.</strong> Confirming and rejecting need a person,
 *       {@code edrak.validate} and validate authority over the pain's area.
 *       Agents never decide, whatever they hold. Every act writes an audit
 *       row, a validation record and an outbox event in its transaction, and a
 *       proposal waits on "What needs you".</li>
 *   <li><strong>Clearance.</strong> A solution whose current wording is above
 *       the caller's clearance is not found, not forbidden; proposals are seen
 *       only by callers who may read proposals.</li>
 * </ul>
 */
@Service
public class SolutionRegister {

    public static final String OBJECT_VERSION = "SOLUTION_VERSION";

    public static final String ACTION_PROPOSED = "SOLUTION_PROPOSED";
    public static final String ACTION_CONFIRMED = "SOLUTION_CONFIRMED";
    public static final String ACTION_SUPERSEDED = "SOLUTION_SUPERSEDED";
    public static final String ACTION_REJECTED = "SOLUTION_REJECTED";
    public static final String ACTION_WITHDRAWN = "SOLUTION_WITHDRAWN";
    public static final String ACTION_READ = "SOLUTION_READ";
    public static final String ACTION_LIST_READ = "SOLUTIONS_READ";

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;
    private static final int MINIMUM_WORDS = 3;

    /**
     * What was put on the record.
     *
     * @param domainCode the pain's area: whose authority decides
     * @param created    whether a new solution was minted (false: the identity was already held)
     * @param newVersion whether a version was written now (false: the same content already stood, and is returned)
     * @param confidence 0.5 for an outside agent's suggestion, otherwise null
     */
    public record Proposed(String ref, long version, String state, String painRef, String domainCode,
                           boolean created, boolean newVersion, String origin, BigDecimal confidence) {
    }

    /**
     * What a recall narrows to. Every field is optional; together they narrow.
     *
     * @param experienceRef by {@code EXP-} id or code
     * @param text          matched, in its normal form, against the title, summary and how it removes the pain
     */
    public record Filter(String painRef, String experienceRef, String text, Integer limit) {
    }

    /** What an origin resolved to: the origin itself, and the confidence it fixes (null unless external). */
    private record Provenance(SolutionOrigin origin, BigDecimal confidence) {
    }

    private final SolutionRepository solutionRepository;
    private final SolutionVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final PainRepository pains;
    private final PainRegister painRegister;
    private final ExperienceRepository experiences;
    private final BusinessServiceRepository services;
    private final TransactionPatternRepository transactionPatterns;
    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final AuthorityService authorityService;
    private final CitationService citations;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIds;
    private final Withdrawals withdrawals;
    private final Clock clock;

    @PersistenceContext
    private EntityManager entityManager;

    public SolutionRegister(SolutionRepository solutionRepository, SolutionVersionRepository versionRepository,
                            ValidationRecordRepository validationRepository, PainRepository pains,
                            PainRegister painRegister, ExperienceRepository experiences,
                            BusinessServiceRepository services, TransactionPatternRepository transactionPatterns,
                            AgentSessionRepository sessions, AgentSessionTurnRepository turns,
                            AuthorityService authorityService, CitationService citations, AuditService auditService,
                            OutboxRecorder outboxRecorder, PublicIdSequence publicIds, Withdrawals withdrawals,
                            Clock clock) {
        this.solutionRepository = solutionRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.pains = pains;
        this.painRegister = painRegister;
        this.experiences = experiences;
        this.services = services;
        this.transactionPatterns = transactionPatterns;
        this.sessions = sessions;
        this.turns = turns;
        this.authorityService = authorityService;
        this.citations = citations;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIds = publicIds;
        this.withdrawals = withdrawals;
        this.clock = clock;
    }

    /** The identity's normal form: the verbatim-quote matcher's, so titles compare as quotes do. */
    public static String normalise(String title) {
        return title == null ? "" : CitationService.normalise(title);
    }

    // =========================================================================
    // writes
    // =========================================================================

    /**
     * Puts a solution on the record as PROPOSED, or finds the one holding its
     * identity. Nothing here confirms.
     */
    @Transactional
    public Proposed propose(ProposeSolutionCommand c, CallerIdentity caller) {
        return propose(c, null, caller);
    }

    /**
     * As {@link #propose(ProposeSolutionCommand, CallerIdentity)}, and, with
     * {@code supersedes}, the correction in one step (ADR-081, decision 2):
     * the pending version named is withdrawn on the person's words and this
     * wording becomes the next version, recording the one it superseded.
     * Both in this transaction, or neither.
     */
    @Transactional
    public Proposed propose(ProposeSolutionCommand c, Supersedes supersedes, CallerIdentity caller) {
        requireProposeScope(caller);
        var provenance = resolveOrigin(c.origin(), c.externalRef(), caller);
        var resolved = resolve(c, caller);
        if (provenance.origin() == SolutionOrigin.AGENT) {
            requirePersonsWords(c, caller);
        }
        var normalized = normalise(c.title());
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("A solution needs a title with words in it.");
        }
        lockIdentity("solution:" + resolved.painRef() + ":" + normalized);

        var now = clock.instant();
        var existing = solutionRepository.findLive(resolved.painRef(), normalized);
        if (existing.isEmpty()) {
            if (supersedes != null) {
                throw Supersedes.notPending(c.title(), supersedes.version(),
                        "no live solution to " + resolved.painRef() + " is called «" + c.title() + "»");
            }
            var solution = solutionRepository.save(new Solution(publicIds.nextSolutionPublicId(), resolved.painRef(),
                    resolved.domainCode(), normalized, caller.subject(), now));
            var v = persistProposal(solution, 1L, null, c, resolved, provenance, caller, now);
            return proposed(v, true, true);
        }
        var solution = existing.get();
        var all = versionRepository.findBySolutionIdOrderByVersionDesc(solution.getId());
        var hash = ContentHash.sha256Hex(SolutionVersion.canonicalContent(c, resolved));
        var pending = all.stream().filter(v -> v.getState() == LifecycleState.PROPOSED).findFirst();
        if (supersedes != null) {
            var named = supersedes.requireFor(solution.getPublicId());
            var replaced = all.stream().filter(v -> v.getVersion() == named).findFirst()
                    .orElseThrow(() -> Supersedes.notPending(solution.getPublicId(), named,
                            solution.getPublicId() + " has no version " + named));
            if (replaced.getState() == LifecycleState.PROPOSED && replaced.getContentHash().equals(hash)) {
                return proposed(replaced, false, false);
            }
            var next = all.getFirst().getVersion() + 1;
            var word = withdrawals.require(proposal(solution, replaced), new Withdrawals.Request(c.sessionId(),
                    Supersedes.reason(next), supersedes.sourceQuotes()), caller);
            withdrawVersion(solution, replaced, word, next, caller);
            return proposed(persistProposal(solution, next, named, c, resolved, provenance, caller, now), false,
                    true);
        }
        if (pending.isPresent()) {
            if (pending.get().getContentHash().equals(hash)) {
                return proposed(pending.get(), false, false);
            }
            throw new RefusedException("SOLUTION_PENDING", 409, solution.getPublicId() + " version "
                    + pending.get().getVersion() + " already waits for a person's decision; one pending wording "
                    + "per solution.", "Let the authority over " + solution.getDomainCode() + " decide it first; "
                    + "when the person corrected it, propose the correction with supersedes {version: "
                    + pending.get().getVersion() + ", sourceQuotes} quoting them; or propose a solution with a "
                    + "different title. Nothing was recorded.", "supersedes");
        }
        var confirmed = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst();
        if (confirmed.isPresent() && confirmed.get().getContentHash().equals(hash)) {
            return proposed(confirmed.get(), false, false);
        }
        var next = all.isEmpty() ? 1L : all.getFirst().getVersion() + 1;
        var v = persistProposal(solution, next, confirmed.map(SolutionVersion::getVersion).orElse(null), c, resolved,
                provenance, caller, now);
        return proposed(v, false, true);
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, SolutionVersion candidate, String publicId) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, OBJECT_VERSION, candidate.getId(), publicId, candidate.getVersion(),
                    candidate.getProposedBy(), java.util.Collections.singletonList(candidate.getDomainCode()));
        }
    }

    /** PROPOSED → CONFIRMED; the previous CONFIRMED wording, if any, is SUPERSEDED. */
    @Transactional
    public SolutionVersion confirm(String ref, long version, String reason, boolean acceptUnresolvedEvidence,
                                   CallerIdentity caller) {
        var candidate = requireVisibleVersion(ref, version, caller);
        var solution = lock(candidate.getSolution());
        requireDecider(caller, ACTION_CONFIRMED, candidate.getId(), solution.getPublicId(), version,
                candidate.getDomainCode());
        refuseOwn(caller, ACTION_CONFIRMED, candidate, solution.getPublicId());
        requireLive(solution);
        requireProposed(solution, candidate);
        var crossed = requireResolvedEvidence(candidate.getId(), solution.getPublicId(), version,
                acceptUnresolvedEvidence, caller, reason);
        var now = clock.instant();
        var level = authorityService.authorityLevelOf(caller);
        var detail = new HashMap<String, Object>();
        detail.put("reason", String.valueOf(reason));
        detail.put("painRef", candidate.getPainRef());
        detail.put("domainCode", candidate.getDomainCode());
        detail.put("origin", candidate.getOrigin().name());
        if (crossed > 0) {
            detail.put("acceptedUnresolvedEvidence", crossed);
        }
        versionRepository.findBySolutionIdAndState(solution.getId(), LifecycleState.CONFIRMED).ifPresent(previous -> {
            previous.transitionTo(LifecycleState.SUPERSEDED);
            // ux_solution_confirmed is not deferrable: the incumbent stands down first.
            versionRepository.saveAndFlush(previous);
            validationRepository.save(new ValidationRecord(previous.getId(), OBJECT_VERSION,
                    ValidationDecision.SUPERSEDE, "Superseded by version %d.".formatted(version),
                    caller.subject(), caller.function(), level, now, CorrelationId.current()));
            auditService.recordAllowed(caller, ACTION_SUPERSEDED, OBJECT_VERSION, previous.getId(),
                    solution.getPublicId(), previous.getVersion(), Map.of("supersededBy", version));
            event(EventType.SOLUTION_SUPERSEDED, previous);
            detail.put("supersededVersion", previous.getVersion());
        });
        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.APPROVE,
                reason, caller.subject(), caller.function(), level, now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRMED, OBJECT_VERSION, candidate.getId(),
                solution.getPublicId(), version, detail);
        event(EventType.SOLUTION_CONFIRMED, candidate);
        return initialized(candidate);
    }

    /**
     * PROPOSED → REJECTED, with a reason. When nothing of the solution is left
     * standing it is retired: archived with the rejection as the reason, so it
     * no longer holds its title against the pain.
     */
    @Transactional
    public SolutionVersion reject(String ref, long version, String reason, CallerIdentity caller) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Rejecting a solution needs a reason.");
        }
        var candidate = requireVisibleVersion(ref, version, caller);
        var solution = lock(candidate.getSolution());
        requireDecider(caller, ACTION_REJECTED, candidate.getId(), solution.getPublicId(), version,
                candidate.getDomainCode());
        refuseOwn(caller, ACTION_REJECTED, candidate, solution.getPublicId());
        requireProposed(solution, candidate);
        var now = clock.instant();
        candidate.recordRejection(caller.subject(), now, reason);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.REJECT,
                reason, caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var standing = versionRepository.findBySolutionIdOrderByVersionDesc(solution.getId()).stream()
                .anyMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason);
        if (!standing && !solution.isArchived()) {
            solution.recordArchive(caller.subject(), now, "Rejected: " + reason);
            detail.put("retired", true);
        }
        auditService.recordAllowed(caller, ACTION_REJECTED, OBJECT_VERSION, candidate.getId(),
                solution.getPublicId(), version, detail);
        event(EventType.SOLUTION_REJECTED, candidate);
        return initialized(candidate);
    }

    /**
     * PROPOSED → WITHDRAWN on the person's word (ADR-081, decision 1): the
     * proposing agent, its session, the person's words after it; a solution
     * left with nothing standing is retired, as a rejection retires it. Not a
     * judgement: nobody decided it.
     */
    @Transactional
    public Withdrawals.Withdrawn withdraw(String ref, long version, Withdrawals.Request request,
                                          CallerIdentity caller) {
        var candidate = requireVisibleVersion(ref, version, caller);
        var solution = lock(candidate.getSolution());
        var word = withdrawals.require(proposal(solution, candidate), request, caller);
        return withdrawVersion(solution, candidate, word, null, caller);
    }

    // =========================================================================
    // reads
    // =========================================================================

    /** The version a reader sees: the CONFIRMED one, else the latest they may read. */
    @Transactional(readOnly = true)
    public SolutionVersion require(String ref, CallerIdentity caller) {
        var solution = requireVisibleSolution(ref, caller);
        var visible = visibleVersions(solution, caller);
        var chosen = visible.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(visible.getFirst());
        auditService.recordRead(caller, ACTION_READ, OBJECT_VERSION, chosen.getId(), solution.getPublicId(),
                chosen.getVersion(), Map.of("state", chosen.getState().name()));
        return initialized(chosen);
    }

    /** Every version of a solution the caller may read, newest first. */
    @Transactional(readOnly = true)
    public List<SolutionVersion> versions(String ref, CallerIdentity caller) {
        var solution = requireVisibleSolution(ref, caller);
        var visible = visibleVersions(solution, caller);
        visible.forEach(this::initialized);
        return visible;
    }

    /**
     * The solutions on the record that match {@code filter}: one per live
     * solution, its CONFIRMED wording else its PROPOSED one (proposals only to
     * callers who may read them), confirmed first, clearance-filtered.
     */
    @Transactional(readOnly = true)
    public List<SolutionVersion> recall(Filter filter, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading solutions takes the %s scope."
                    .formatted(CallerIdentity.SCOPE_READ));
        }
        var f = filter == null ? new Filter(null, null, null, null) : filter;
        var pain = upper(f.painRef());
        var experience = f.experienceRef() == null || f.experienceRef().isBlank() ? null
                : experienceId(f.experienceRef().strip()).orElse(f.experienceRef().strip());
        var text = f.text() == null || f.text().isBlank() ? null : normalise(f.text());
        var limit = f.limit() == null || f.limit() < 1 ? DEFAULT_LIMIT : Math.min(f.limit(), MAX_LIMIT);
        var states = caller.mayReadProposals() ? EnumSet.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED)
                : EnumSet.of(LifecycleState.CONFIRMED);
        var current = new LinkedHashMap<UUID, SolutionVersion>();
        for (var v : versionRepository.findLiveInStates(states)) {
            current.merge(v.getSolution().getId(), v,
                    (a, b) -> a.getState() == LifecycleState.CONFIRMED ? a : b.getState() == LifecycleState.CONFIRMED ? b : a);
        }
        var out = new ArrayList<SolutionVersion>();
        for (var v : current.values()) {
            if (!caller.mayRead(v.getClassification())
                    || (pain != null && !pain.equals(v.getPainRef()))
                    || (experience != null && !experience.equals(v.getExperienceRef()))
                    || (text != null && !normalise(String.join(" ", v.getTitle(), v.getSummary(),
                    v.getHowItRemovesThePain())).contains(text))) {
                continue;
            }
            out.add(initialized(v));
        }
        out.sort(Comparator.comparing((SolutionVersion v) -> v.getState() != LifecycleState.CONFIRMED)
                .thenComparing(SolutionVersion::getTitle, String.CASE_INSENSITIVE_ORDER));
        var result = out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("pain", pain == null ? "" : pain);
        detail.put("experience", experience == null ? "" : experience);
        detail.put("returned", result.size());
        auditService.recordRead(caller, ACTION_LIST_READ, OBJECT_VERSION, null, null, null, detail);
        return result;
    }

    /** What waits for the caller's decision: proposed wordings over areas they hold authority over. */
    @Transactional(readOnly = true)
    public List<SolutionVersion> listForReview(CallerIdentity caller) {
        var out = new ArrayList<SolutionVersion>();
        if (!caller.mayReadProposals() || caller.isAgent()) {
            return out;
        }
        for (var v : versionRepository.findLiveInStates(EnumSet.of(LifecycleState.PROPOSED))) {
            if (caller.mayRead(v.getClassification())
                    && authorityService.canValidate(caller, List.of(v.getDomainCode()))) {
                out.add(initialized(v));
            }
        }
        return out;
    }

    // =========================================================================
    // the rules a proposal must pass, before anything is written
    // =========================================================================

    private void requireProposeScope(CallerIdentity caller) {
        if (caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            return;
        }
        auditService.recordDenied(caller, ACTION_PROPOSED, OBJECT_VERSION, null, null, null,
                Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
        throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
    }

    /**
     * The origin follows the caller unless Java names an outside agent's
     * suggestion: a person proposes as PERSON, an agent as AGENT, and neither
     * may claim the other's. EXTERNAL_AGENT names its {@code ENR-} request and
     * carries the fixed confidence; no other origin carries either.
     */
    private Provenance resolveOrigin(SolutionOrigin requested, String externalRef, CallerIdentity caller) {
        if (requested == SolutionOrigin.EXTERNAL_AGENT) {
            new ExternalSuggestion(externalRef);
            return new Provenance(SolutionOrigin.EXTERNAL_AGENT, ExternalSuggestion.CONFIDENCE);
        }
        if (externalRef != null) {
            throw new IllegalArgumentException(
                    "An ENR- reference belongs to an outside agent's suggestion (origin EXTERNAL_AGENT) only.");
        }
        var own = caller.isAgent() ? SolutionOrigin.AGENT : SolutionOrigin.PERSON;
        if (requested != null && requested != own) {
            auditService.recordDenied(caller, ACTION_PROPOSED, OBJECT_VERSION, null, null, null,
                    Map.of("reason", "origin " + requested + " claimed by " + caller.actorType()));
            throw new NotAuthorizedException("A %s proposes as %s, not %s."
                    .formatted(caller.isAgent() ? "agent" : "person", own, requested));
        }
        return new Provenance(own, null);
    }

    /** The pain, the experience, the services and transaction patterns: each must be on the record. */
    private SolutionVersion.Resolved resolve(ProposeSolutionCommand c, CallerIdentity caller) {
        var pain = pains.findByPublicId(c.painRef()).orElse(null);
        if (pain != null && pain.isMerged()) {
            throw new RefusedException("PAIN_MERGED", 422, c.painRef() + " was merged into "
                    + pain.getMergedInto().getPublicId() + "; a solution answers the pain that stands.",
                    "Propose it against " + pain.getMergedInto().getPublicId() + ". Nothing was recorded.");
        }
        var standing = pain == null || pain.isArchived() ? Optional.<com.isc.edrak.pain.PainVersion>empty()
                : painRegister.find(c.painRef(), caller);
        if (standing.isEmpty()) {
            throw References.unknown("painRef", "pain", PublicIds.PAIN_PREFIX, List.of(c.painRef()),
                    "bring it with edrak.propose_pain");
        }
        var painVersion = standing.get();
        String experience = null;
        if (c.experienceRef() != null) {
            experience = experienceId(c.experienceRef())
                    .orElseThrow(() -> References.unknown("experienceRef", "experience", PublicIds.EXPERIENCE_PREFIX,
                            List.of(c.experienceRef()), "propose the experience"));
        }
        References.requireKnown("serviceRefs", "service", PublicIds.SERVICE_PREFIX, c.serviceRefs(),
                r -> services.findByPublicId(r).filter(s -> !s.isArchived()).isPresent(), "propose the service first");
        References.requireKnown("transactionPatternRefs", "transaction pattern", PublicIds.TRANSACTION_PATTERN_PREFIX,
                c.transactionPatternRefs(),
                r -> transactionPatterns.findByPublicId(r).filter(p -> !p.isArchived()).isPresent(),
                "propose the transaction pattern first");
        var floor = painVersion.getClassification();
        var classification = c.classification() == null ? floor : c.classification();
        if (!classification.isAtLeastAsSensitiveAs(floor)) {
            throw new RefusedException("CLASSIFICATION_BELOW_PAIN", 422, "A solution to " + c.painRef() + " is at "
                    + "least as classified as the pain (" + floor + "), not " + classification + ".",
                    "Leave the classification out to take the pain's, or raise it.");
        }
        if (!caller.mayRead(classification)) {
            throw new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 422, "The classification "
                    + classification + " is above this credential's clearance (" + caller.clearance() + ").",
                    "Lower the classification, or have someone cleared to it propose the solution.");
        }
        return new SolutionVersion.Resolved(painVersion.getPain().getPublicId(), experience,
                painVersion.getAreaCode(), classification);
    }

    /** An {@code EXP-} id or an experience code, as the public id of the experience it names. */
    private Optional<String> experienceId(String ref) {
        return experiences.findByPublicId(ref.toUpperCase(Locale.ROOT))
                .or(() -> experiences.findByCode(ref))
                .map(com.isc.edrak.experience.Experience::getPublicId);
    }

    /**
     * From an agent, the words are the person's, as {@code edrak.propose_pain}
     * holds them: the session is the agent's own, there is at least one quote,
     * and each is found word for word in a person's statement turn of it.
     */
    private void requirePersonsWords(ProposeSolutionCommand c, CallerIdentity caller) {
        var session = sessionOf(c.sessionId(), caller);
        if (c.evidence().quotes().isEmpty()) {
            throw new RefusedException("QUOTES_REQUIRED", 422, "A solution an agent proposes rests on the person's "
                    + "own words: send at least one quote, verbatim from a person's turn of " + session.getPublicId()
                    + ".", "Quote what the person said about the pain or what would remove it.");
        }
        var spoken = turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream()
                .filter(AgentSessionTurn::isStatement).map(AgentSessionTurn::getText)
                .filter(t -> t != null && !t.isBlank()).map(CitationService::normalise).toList();
        for (var q : c.evidence().quotes()) {
            var needle = CitationService.normalise(q);
            if (needle.split(" ").length < MINIMUM_WORDS || spoken.stream().noneMatch(t -> t.contains(needle))) {
                throw new RefusedException("QUOTE_NOT_THE_PERSONS", 422, "«" + clip(q) + "» is not found, word for "
                        + "word, in a person's turn of " + session.getPublicId() + " (at least three words). Quote "
                        + "the person exactly as they spoke, from that session, and sync the turn first.",
                        "Quote the person verbatim; never paraphrase or translate.");
            }
        }
    }

    private AgentSession sessionOf(String sessionId, CallerIdentity caller) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new RefusedException("SESSION_REQUIRED", 422, "A solution is proposed from the session the person "
                    + "said it in: send the sessionId edrak.relationship_open gave you.", "Send sessionId.");
        }
        var session = sessions.findByPublicId(sessionId.strip()).orElse(null);
        if (session == null || session.getAgentId() == null || caller.agentId() == null
                || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
            throw new RefusedException("QUOTE_NOT_FROM_YOUR_SESSIONS", 422, sessionId.strip() + " is not one of "
                    + "your sessions; a person's words come from the sessions you hold with them.",
                    "Propose the solution from your own session with the person.");
        }
        return session;
    }

    /** A person, edrak.validate, and authority over the pain's area. */
    private void requireDecider(CallerIdentity caller, String action, UUID objectId, String ref, Long version,
                                String area) {
        String refusal = null;
        if (caller.isAgent()) {
            refusal = "An agent may propose a solution but never confirm or reject one.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            refusal = "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        } else if (!authorityService.canValidate(caller, List.of(area))) {
            refusal = "Function %s holds no validation authority over %s.".formatted(caller.function(), area);
        }
        if (refusal == null) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_VERSION, objectId, ref, version,
                Map.of("function", String.valueOf(caller.function()), "actorType", caller.actorType().name(),
                        "area", area));
        throw new NotAuthorizedException(refusal);
    }

    /**
     * The citation gate's two presses (ADR-036): quotes no sealed statement
     * holds yet refuse the confirmation unless the person presses again.
     * Returns how many were crossed.
     */
    private int requireResolvedEvidence(UUID objectId, String ref, Long version, boolean accept,
                                        CallerIdentity caller, String reason) {
        var unresolved = citations.unresolvedFor(OBJECT_VERSION, objectId).stream()
                .map(ObjectSourceRef::getQuote).filter(Objects::nonNull).toList();
        if (unresolved.isEmpty()) {
            return 0;
        }
        if (!accept) {
            auditService.recordDenied(caller, ACTION_CONFIRMED, OBJECT_VERSION, objectId, ref, version,
                    Map.of("reason", "evidence does not resolve", "unresolvedQuotes", unresolved.size()));
            throw new RefusedException("EVIDENCE_UNRESOLVED", 409, unresolved.size() + " quote(s) of " + ref
                    + " are not yet bound to a sealed statement (usually the session they came from is not sealed); "
                    + "confirming over them takes acceptUnresolvedEvidence, and the crossing is on the record.",
                    "Seal the session first, or confirm again with acceptUnresolvedEvidence if you know the words stand.");
        }
        // The second press is recorded with why it was pressed (ADR-036 amendment 2).
        com.isc.edrak.provenance.EvidenceOverride.requireReason(reason, unresolved.size(), auditService, caller,
                ACTION_CONFIRMED, OBJECT_VERSION, objectId, ref, version);
        return unresolved.size();
    }

    /** Concurrent proposals of one identity serialise here, so two agents naming it at once still make one. */
    private void lockIdentity(String key) {
        entityManager.createNativeQuery("select count(*) from (select pg_advisory_xact_lock(hashtext(:key))) l")
                .setParameter("key", key).getSingleResult();
    }

    /** Locks the identity row and re-reads it, so racing deciders serialise and the loser is refused. */
    private Solution lock(Solution solution) {
        entityManager.refresh(solution, LockModeType.PESSIMISTIC_WRITE);
        return solution;
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private SolutionVersion persistProposal(Solution solution, long version, Long supersedes, ProposeSolutionCommand c,
                                            SolutionVersion.Resolved resolved, Provenance provenance,
                                            CallerIdentity caller, Instant now) {
        var candidate = versionRepository.save(new SolutionVersion(solution, version, supersedes, c, resolved,
                provenance.origin(), provenance.confidence(), caller.subject(), now));
        citations.cite(OBJECT_VERSION, candidate.getId(), solution.getPublicId(), version, List.of(),
                c.evidence().quotes(), caller);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("painRef", resolved.painRef());
        detail.put("domainCode", resolved.domainCode());
        detail.put("kind", c.kind().name());
        detail.put("title", c.title());
        detail.put("classification", resolved.classification().name());
        detail.put("origin", provenance.origin().name());
        detail.put("sessionRef", c.sessionId() == null ? "" : c.sessionId());
        if (provenance.confidence() != null) {
            detail.put("confidence", provenance.confidence());
            detail.put("externalRef", c.externalRef());
        }
        detail.put("experienceRef", resolved.experienceRef() == null ? "" : resolved.experienceRef());
        detail.put("serviceRefs", c.serviceRefs());
        detail.put("transactionPatternRefs", c.transactionPatternRefs());
        detail.put("evidence", c.evidence().turns());
        detail.put("contentHash", candidate.getContentHash());
        auditService.recordAllowed(caller, ACTION_PROPOSED, OBJECT_VERSION, candidate.getId(), solution.getPublicId(),
                version, detail);
        event(EventType.SOLUTION_PROPOSED, candidate);
        return candidate;
    }

    /** The withdrawal itself; a supersession retires nothing, its correction is written next. */
    private Withdrawals.Withdrawn withdrawVersion(Solution solution, SolutionVersion candidate,
                                                  Withdrawals.PersonsWord word, Long supersededBy,
                                                  CallerIdentity caller) {
        var now = clock.instant();
        candidate.transitionTo(LifecycleState.WITHDRAWN);
        // ux_solution_proposed is not deferrable: the withdrawn wording stands down before its correction.
        versionRepository.saveAndFlush(candidate);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.WITHDRAW,
                word.reason(), caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var retired = false;
        if (supersededBy == null && !solution.isArchived() && versionRepository
                .findBySolutionIdOrderByVersionDesc(solution.getId()).stream()
                .noneMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED)) {
            solution.recordArchive(caller.subject(), now, "Withdrawn: " + word.reason());
            retired = true;
        }
        var withdrawal = withdrawals.record(proposal(solution, candidate), word, supersededBy);
        auditService.recordAllowed(caller, ACTION_WITHDRAWN, OBJECT_VERSION, candidate.getId(),
                solution.getPublicId(), candidate.getVersion(), word.detail(supersededBy, retired));
        event(EventType.SOLUTION_WITHDRAWN, candidate);
        return new Withdrawals.Withdrawn(solution.getPublicId(), candidate.getVersion(), candidate.getState().name(),
                retired, withdrawal);
    }

    private Withdrawals.Proposal proposal(Solution solution, SolutionVersion v) {
        return new Withdrawals.Proposal(ProposalKind.SOLUTION, solution.getPublicId(), v.getVersion(),
                solution.getId(), v.getState(), v.getProposedBy(), v.getProposedAt(), v.getSessionRef(),
                v.getTitle(), List.of(v.getDomainCode()), v.getClassification());
    }

    private Proposed proposed(SolutionVersion v, boolean created, boolean newVersion) {
        return new Proposed(v.getSolution().getPublicId(), v.getVersion(), v.getState().name(), v.getPainRef(),
                v.getDomainCode(), created, newVersion, v.getOrigin().name(), v.getConfidence());
    }

    private void event(EventType type, SolutionVersion v) {
        outboxRecorder.record(type, OutboxRecorder.AGGREGATE_SOLUTION, v.getSolution().getId(),
                v.getSolution().getPublicId(), v.getVersion(), Map.of("state", v.getState().name(),
                        "painRef", v.getPainRef(), "domainCode", v.getDomainCode(),
                        "contentHash", v.getContentHash()));
    }

    private static void requireLive(Solution solution) {
        if (solution.isArchived()) {
            throw new IllegalStateException("%s is retired: %s".formatted(solution.getPublicId(),
                    solution.getArchiveReason()));
        }
    }

    private static void requireProposed(Solution solution, SolutionVersion candidate) {
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("%s version %d is %s, not PROPOSED."
                    .formatted(solution.getPublicId(), candidate.getVersion(), candidate.getState()));
        }
    }

    private static boolean versionVisible(SolutionVersion v, CallerIdentity caller) {
        return caller.mayRead(v.getClassification())
                && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    private boolean isVisible(Solution solution, CallerIdentity caller) {
        var all = versionRepository.findBySolutionIdOrderByVersionDesc(solution.getId());
        if (all.isEmpty()) {
            return false;
        }
        var current = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(all.getFirst());
        return caller.mayRead(current.getClassification()) && all.stream().anyMatch(v -> versionVisible(v, caller));
    }

    private List<SolutionVersion> visibleVersions(Solution solution, CallerIdentity caller) {
        return versionRepository.findBySolutionIdOrderByVersionDesc(solution.getId()).stream()
                .filter(v -> versionVisible(v, caller)).toList();
    }

    private Solution requireVisibleSolution(String ref, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading solutions takes the %s scope."
                    .formatted(CallerIdentity.SCOPE_READ));
        }
        return Optional.ofNullable(ref).filter(r -> !r.isBlank())
                .flatMap(r -> solutionRepository.findByPublicId(r.strip().toUpperCase(Locale.ROOT)))
                .filter(s -> isVisible(s, caller))
                .orElseThrow(() -> new SolutionNotFoundException(ref));
    }

    private SolutionVersion requireVisibleVersion(String ref, long version, CallerIdentity caller) {
        var solution = requireVisibleSolution(ref, caller);
        return versionRepository.findBySolutionIdAndVersion(solution.getId(), version)
                .filter(v -> versionVisible(v, caller))
                .orElseThrow(() -> new SolutionNotFoundException(ref, version));
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String clip(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80) + "…";
    }

    // detach-safe results (open-in-view is off)
    private SolutionVersion initialized(SolutionVersion v) {
        Hibernate.initialize(v.getSolution());
        return v;
    }
}
