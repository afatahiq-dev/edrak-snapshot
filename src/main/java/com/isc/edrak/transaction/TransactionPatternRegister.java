package com.isc.edrak.transaction;

import com.isc.edrak.common.ContentHash;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.domain.DomainGuard;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.withdrawal.ProposalKind;
import com.isc.edrak.withdrawal.Supersedes;
import com.isc.edrak.withdrawal.Withdrawals;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The transaction pattern register: the one place transaction patterns are
 * written and read (ADR-070, serving ADR-069).
 *
 * <p>The contract, which is the component register's applied to a pattern:
 * <ul>
 *   <li><strong>Identity.</strong> A pattern is its first domain plus its name
 *       in the citation matcher's normal form. Proposing finds the live
 *       pattern holding that identity before minting another; concurrent
 *       proposals of one identity serialise on an advisory lock. The same
 *       content proposed again returns what stands; different content becomes
 *       the next version when nothing is pending, and is refused while a
 *       wording waits for a person (one pending wording per pattern), unless
 *       it supersedes that wording on the person's words (ADR-081).</li>
 *   <li><strong>Withdrawal.</strong> The agent that proposed a wording may
 *       withdraw it, from the session it was proposed in, quoting the person
 *       taking it back ({@link Withdrawals}); WITHDRAWN is terminal, and never
 *       a judgement.</li>
 *   <li><strong>Who proposes.</strong> Anyone holding {@code edrak.propose}:
 *       Nawaar with its experts over MCP (origin AGENT), a person at the
 *       console or over REST (PERSON), and Helix's suggestions through the
 *       enrichment path (EXTERNAL_AGENT, its {@code ENR-} request, confidence
 *       0.5). A proposal is not truth.</li>
 *   <li><strong>References.</strong> Every {@code EXP-} and {@code SVC-} it
 *       names must exist when it is proposed; an unknown one refuses the whole
 *       proposal before anything is written.</li>
 *   <li><strong>Governance.</strong> Confirming and rejecting need a person,
 *       {@code edrak.validate} and validate authority over every one of its
 *       domains. Agents never decide, whatever they hold. Every act writes an
 *       audit row, a validation record and an outbox event in its transaction,
 *       and a proposal waits on "What needs you".</li>
 *   <li><strong>Evidence.</strong> Quotes are cited like every proposal's; a
 *       confirmation over quotes no sealed statement holds yet takes the second
 *       press ({@code acceptUnresolvedEvidence}).</li>
 *   <li><strong>Clearance.</strong> A pattern whose current wording is above the
 *       caller's clearance is not found, not forbidden; proposals are seen only
 *       by callers who may read proposals.</li>
 * </ul>
 */
@Service
public class TransactionPatternRegister {

    public static final String OBJECT_VERSION = "TRANSACTION_PATTERN_VERSION";

    public static final String ACTION_PROPOSED = "TRANSACTION_PATTERN_PROPOSED";
    public static final String ACTION_CONFIRMED = "TRANSACTION_PATTERN_CONFIRMED";
    public static final String ACTION_SUPERSEDED = "TRANSACTION_PATTERN_SUPERSEDED";
    public static final String ACTION_REJECTED = "TRANSACTION_PATTERN_REJECTED";
    public static final String ACTION_WITHDRAWN = "TRANSACTION_PATTERN_WITHDRAWN";
    public static final String ACTION_READ = "TRANSACTION_PATTERN_READ";
    public static final String ACTION_LIST_READ = "TRANSACTION_PATTERNS_READ";

    private static final String NOUN = "transaction pattern";
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    /**
     * What was put on the record.
     *
     * @param created    whether a new pattern was minted (false: the identity was already held)
     * @param newVersion whether a version was written now (false: the same content already stood, and is returned)
     * @param confidence 0.5 for an outside agent's suggestion, otherwise null
     */
    public record Proposed(String ref, long version, String state, boolean created, boolean newVersion,
                           String origin, BigDecimal confidence) {
    }

    /**
     * What a recall narrows to. Every field is optional; together they narrow.
     *
     * @param text matched, in its normal form, against the name, summary and where else it is seen
     */
    public record Filter(String domainCode, String experienceRef, String serviceRef, String text, Integer limit) {
    }

    private final TransactionPatternRepository patternRepository;
    private final TransactionPatternVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final DomainGuard domainGuard;
    private final CitationService citations;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIds;
    private final TransactionGovernance governance;
    private final Withdrawals withdrawals;
    private final Clock clock;

    public TransactionPatternRegister(TransactionPatternRepository patternRepository,
                                      TransactionPatternVersionRepository versionRepository,
                                      ValidationRecordRepository validationRepository,
                                      AuthorityService authorityService, DomainGuard domainGuard,
                                      CitationService citations, AuditService auditService,
                                      OutboxRecorder outboxRecorder, PublicIdSequence publicIds,
                                      TransactionGovernance governance, Withdrawals withdrawals, Clock clock) {
        this.patternRepository = patternRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.domainGuard = domainGuard;
        this.citations = citations;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIds = publicIds;
        this.governance = governance;
        this.withdrawals = withdrawals;
        this.clock = clock;
    }

    /** The identity's normal form: the verbatim-quote matcher's, so names compare as quotes do. */
    public static String normalise(String name) {
        return name == null ? "" : CitationService.normalise(name);
    }

    // =========================================================================
    // writes
    // =========================================================================

    /**
     * Puts a transaction pattern on the record as PROPOSED, or finds the one
     * holding its identity. Nothing here confirms.
     */
    @Transactional
    public Proposed propose(ProposeTransactionPatternCommand c, CallerIdentity caller) {
        return propose(c, null, caller);
    }

    /**
     * As {@link #propose(ProposeTransactionPatternCommand, CallerIdentity)},
     * and, with {@code supersedes}, the correction in one step (ADR-081,
     * decision 2): the pending version named is withdrawn on the person's
     * words and this wording becomes the next version, recording the one it
     * superseded. Both in this transaction, or neither.
     */
    @Transactional
    public Proposed propose(ProposeTransactionPatternCommand c, Supersedes supersedes, CallerIdentity caller) {
        governance.requireProposeScope(caller, ACTION_PROPOSED, OBJECT_VERSION, null);
        var provenance = governance.resolveOrigin(c.origin(), c.externalRef(), caller, ACTION_PROPOSED,
                OBJECT_VERSION);
        if (!caller.mayRead(c.classification())) {
            throw new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 422, "The classification "
                    + c.classification() + " is above this credential's clearance (" + caller.clearance() + ").",
                    "Lower the classification, or have someone cleared to it propose the pattern.");
        }
        domainGuard.requireGoverned(c.domainCodes());
        governance.requireExperiences("experienceRefs", c.experienceRefs());
        governance.requireServices("serviceRefs", c.serviceRefs());
        var domain = c.domainCodes().getFirst();
        var normalized = normalise(c.name());
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("A transaction pattern needs a name with words in it.");
        }
        governance.lockIdentity("transaction-pattern:" + domain + ":" + normalized);

        var now = clock.instant();
        var existing = patternRepository.findLive(domain, normalized);
        if (existing.isEmpty()) {
            if (supersedes != null) {
                throw Supersedes.notPending(c.name(), supersedes.version(),
                        "no live transaction pattern in " + domain + " is called «" + c.name() + "»");
            }
            var pattern = patternRepository.save(new TransactionPattern(publicIds.nextTransactionPatternPublicId(),
                    domain, normalized, caller.subject(), now));
            var v = persistProposal(pattern, 1L, null, c, provenance, caller, now);
            return proposed(v, true, true);
        }
        var pattern = existing.get();
        var all = versionRepository.findByPatternIdOrderByVersionDesc(pattern.getId());
        var hash = ContentHash.sha256Hex(TransactionPatternVersion.canonicalContent(domain, c));
        var pending = all.stream().filter(v -> v.getState() == LifecycleState.PROPOSED).findFirst();
        if (supersedes != null) {
            var named = supersedes.requireFor(pattern.getPublicId());
            var replaced = all.stream().filter(v -> v.getVersion() == named).findFirst()
                    .orElseThrow(() -> Supersedes.notPending(pattern.getPublicId(), named,
                            pattern.getPublicId() + " has no version " + named));
            if (replaced.getState() == LifecycleState.PROPOSED && replaced.getContentHash().equals(hash)) {
                return proposed(replaced, false, false);
            }
            var next = all.getFirst().getVersion() + 1;
            var word = withdrawals.require(proposal(pattern, replaced), new Withdrawals.Request(c.originRef(),
                    Supersedes.reason(next), supersedes.sourceQuotes()), caller);
            withdrawVersion(pattern, replaced, word, next, caller);
            return proposed(persistProposal(pattern, next, named, c, provenance, caller, now), false, true);
        }
        if (pending.isPresent()) {
            if (pending.get().getContentHash().equals(hash)) {
                return proposed(pending.get(), false, false);
            }
            throw new RefusedException("TRANSACTION_PATTERN_PENDING", 409, pattern.getPublicId() + " version "
                    + pending.get().getVersion() + " already waits for a person's decision; one pending wording "
                    + "per pattern.", "Let the authority over " + pending.get().getDomainCodes() + " decide it "
                    + "first; when the person corrected it, propose the correction with supersedes {version: "
                    + pending.get().getVersion() + ", sourceQuotes} quoting them; or propose a pattern with a "
                    + "different name. Nothing was recorded.", "supersedes");
        }
        var confirmed = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst();
        if (confirmed.isPresent() && confirmed.get().getContentHash().equals(hash)) {
            return proposed(confirmed.get(), false, false);
        }
        var next = all.isEmpty() ? 1L : all.getFirst().getVersion() + 1;
        var v = persistProposal(pattern, next, confirmed.map(TransactionPatternVersion::getVersion).orElse(null), c,
                provenance, caller, now);
        return proposed(v, false, true);
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, TransactionPatternVersion candidate, String publicId) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, OBJECT_VERSION, candidate.getId(), publicId, candidate.getVersion(),
                    candidate.getProposedBy(), candidate.getDomainCodes());
        }
    }

    /** PROPOSED → CONFIRMED; the previous CONFIRMED wording, if any, is SUPERSEDED. */
    @Transactional
    public TransactionPatternVersion confirm(String ref, long version, String reason, boolean acceptUnresolvedEvidence,
                                             CallerIdentity caller) {
        var candidate = requireVisibleVersion(ref, version, caller);
        var pattern = governance.lock(candidate.getPattern());
        governance.requireDecider(caller, NOUN, ACTION_CONFIRMED, OBJECT_VERSION, candidate.getId(),
                pattern.getPublicId(), version, candidate.getDomainCodes());
        refuseOwn(caller, ACTION_CONFIRMED, candidate, pattern.getPublicId());
        requireLive(pattern);
        requireProposed(pattern, candidate);
        var crossed = governance.requireResolvedEvidence(OBJECT_VERSION, candidate.getId(), pattern.getPublicId(),
                version, acceptUnresolvedEvidence, caller, ACTION_CONFIRMED, reason);
        var now = clock.instant();
        var level = authorityService.authorityLevelOf(caller);
        var detail = new HashMap<String, Object>();
        detail.put("reason", String.valueOf(reason));
        detail.put("domainCodes", candidate.getDomainCodes());
        detail.put("origin", candidate.getOrigin().name());
        if (crossed > 0) {
            detail.put("acceptedUnresolvedEvidence", crossed);
        }
        versionRepository.findByPatternIdAndState(pattern.getId(), LifecycleState.CONFIRMED).ifPresent(previous -> {
            previous.transitionTo(LifecycleState.SUPERSEDED);
            // ux_transaction_pattern_confirmed is not deferrable: the incumbent stands down first.
            versionRepository.saveAndFlush(previous);
            validationRepository.save(new ValidationRecord(previous.getId(), OBJECT_VERSION,
                    ValidationDecision.SUPERSEDE, "Superseded by version %d.".formatted(version),
                    caller.subject(), caller.function(), level, now, CorrelationId.current()));
            auditService.recordAllowed(caller, ACTION_SUPERSEDED, OBJECT_VERSION, previous.getId(),
                    pattern.getPublicId(), previous.getVersion(), Map.of("supersededBy", version));
            event(EventType.TRANSACTION_PATTERN_SUPERSEDED, previous);
            detail.put("supersededVersion", previous.getVersion());
        });
        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.APPROVE,
                reason, caller.subject(), caller.function(), level, now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRMED, OBJECT_VERSION, candidate.getId(),
                pattern.getPublicId(), version, detail);
        event(EventType.TRANSACTION_PATTERN_CONFIRMED, candidate);
        return initialized(candidate);
    }

    /**
     * PROPOSED → REJECTED, with a reason. When nothing of the pattern is left
     * standing it is retired: archived with the rejection as the reason, so it
     * no longer holds its name.
     */
    @Transactional
    public TransactionPatternVersion reject(String ref, long version, String reason, CallerIdentity caller) {
        TransactionGovernance.requireReason(reason, "Rejecting a transaction pattern");
        var candidate = requireVisibleVersion(ref, version, caller);
        var pattern = governance.lock(candidate.getPattern());
        governance.requireDecider(caller, NOUN, ACTION_REJECTED, OBJECT_VERSION, candidate.getId(),
                pattern.getPublicId(), version, candidate.getDomainCodes());
        refuseOwn(caller, ACTION_REJECTED, candidate, pattern.getPublicId());
        requireProposed(pattern, candidate);
        var now = clock.instant();
        candidate.recordRejection(caller.subject(), now, reason);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.REJECT,
                reason, caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var standing = versionRepository.findByPatternIdOrderByVersionDesc(pattern.getId()).stream()
                .anyMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason);
        if (!standing && !pattern.isArchived()) {
            pattern.recordArchive(caller.subject(), now, "Rejected: " + reason);
            detail.put("retired", true);
        }
        auditService.recordAllowed(caller, ACTION_REJECTED, OBJECT_VERSION, candidate.getId(),
                pattern.getPublicId(), version, detail);
        event(EventType.TRANSACTION_PATTERN_REJECTED, candidate);
        return initialized(candidate);
    }

    /**
     * Withdraws a pattern automatic enrichment proposed, because it now lives
     * as a Helix suggestion (the owner, 18 October 2026; V100): PROPOSED →
     * REJECTED with the reason "Moved to Helix suggestions as SUG-…", through
     * the path {@link #reject} takes (validation record, audit, outbox
     * TRANSACTION_PATTERN_REJECTED; a pattern left with nothing standing is
     * retired as a rejection retires it). Only the system withdraws, and only
     * an EXTERNAL_AGENT version still PROPOSED; empty, and nothing written,
     * when it is no longer PROPOSED.
     */
    @Transactional
    public Optional<TransactionPatternVersion> withdrawAsSuggestion(String ref, long version, String suggestionRef,
                                                                    CallerIdentity caller) {
        if (caller.actorType() != com.isc.edrak.security.ActorType.SYSTEM) {
            auditService.recordDenied(caller, ACTION_REJECTED, OBJECT_VERSION, null, ref, version,
                    Map.of("reason", "only the system withdraws a proposal moved to Helix suggestions"));
            throw new NotAuthorizedException("Only the system withdraws a proposal moved to Helix suggestions.");
        }
        if (suggestionRef == null || !suggestionRef.matches("^SUG-\\d{8}$")) {
            throw new IllegalArgumentException("A withdrawal names the SUG- it moved to, not " + suggestionRef + ".");
        }
        var found = patternRepository.findByPublicId(ref).orElseThrow(() -> new TransactionNotFoundException(ref));
        var pattern = governance.lock(found);
        var candidate = versionRepository.findByPatternIdAndVersion(pattern.getId(), version)
                .orElseThrow(() -> new TransactionNotFoundException(ref));
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return Optional.empty();
        }
        if (candidate.getOrigin() != TransactionOrigin.EXTERNAL_AGENT) {
            throw new IllegalStateException(("%s version %d is not an outside agent's suggestion; it is never moved "
                    + "to Helix suggestions.").formatted(ref, version));
        }
        var reason = com.isc.edrak.suggestion.SuggestionMove.reason(suggestionRef);
        var now = clock.instant();
        candidate.recordRejection(caller.subject(), now, reason);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.REJECT,
                reason, caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var standing = versionRepository.findByPatternIdOrderByVersionDesc(pattern.getId()).stream()
                .anyMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason);
        detail.put("movedTo", suggestionRef);
        if (!standing && !pattern.isArchived()) {
            pattern.recordArchive(caller.subject(), now, "Rejected: " + reason);
            detail.put("retired", true);
        }
        auditService.recordAllowed(caller, ACTION_REJECTED, OBJECT_VERSION, candidate.getId(),
                pattern.getPublicId(), version, detail);
        event(EventType.TRANSACTION_PATTERN_REJECTED, candidate);
        return Optional.of(initialized(candidate));
    }

    /**
     * PROPOSED → WITHDRAWN on the person's word (ADR-081, decision 1): only by
     * the agent that proposed it, from the session it was proposed in, quoting
     * the person's turns synced after it ({@link Withdrawals}). Through the
     * path {@link #reject} takes — validation record, audit, outbox
     * TRANSACTION_PATTERN_WITHDRAWN, and a pattern left with nothing standing
     * retired — but not a judgement: nobody decided it.
     */
    @Transactional
    public Withdrawals.Withdrawn withdraw(String ref, long version, Withdrawals.Request request,
                                          CallerIdentity caller) {
        var candidate = requireVisibleVersion(ref, version, caller);
        var pattern = governance.lock(candidate.getPattern());
        var word = withdrawals.require(proposal(pattern, candidate), request, caller);
        return withdrawVersion(pattern, candidate, word, null, caller);
    }

    // =========================================================================
    // reads
    // =========================================================================

    /** The version a reader sees: the CONFIRMED one, else the latest they may read. */
    @Transactional(readOnly = true)
    public TransactionPatternVersion require(String ref, CallerIdentity caller) {
        var pattern = requireVisiblePattern(ref, caller);
        var visible = visibleVersions(pattern, caller);
        var chosen = visible.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(visible.getFirst());
        auditService.recordRead(caller, ACTION_READ, OBJECT_VERSION, chosen.getId(), pattern.getPublicId(),
                chosen.getVersion(), Map.of("state", chosen.getState().name()));
        return initialized(chosen);
    }

    /** Every version of a pattern the caller may read, newest first. */
    @Transactional(readOnly = true)
    public List<TransactionPatternVersion> versions(String ref, CallerIdentity caller) {
        var pattern = requireVisiblePattern(ref, caller);
        var visible = visibleVersions(pattern, caller);
        visible.forEach(this::initialized);
        return visible;
    }

    /**
     * The patterns on the record that match {@code filter}: one per live
     * pattern, its CONFIRMED wording else its PROPOSED one (proposals only to
     * callers who may read them), confirmed first, clearance-filtered.
     */
    @Transactional(readOnly = true)
    public List<TransactionPatternVersion> recall(Filter filter, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading transaction patterns takes the %s scope."
                    .formatted(CallerIdentity.SCOPE_READ));
        }
        var f = filter == null ? new Filter(null, null, null, null, null) : filter;
        var domain = lower(f.domainCode());
        var experience = upper(f.experienceRef());
        var service = upper(f.serviceRef());
        var text = f.text() == null || f.text().isBlank() ? null : normalise(f.text());
        var limit = f.limit() == null || f.limit() < 1 ? DEFAULT_LIMIT : Math.min(f.limit(), MAX_LIMIT);
        var states = caller.mayReadProposals() ? EnumSet.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED)
                : EnumSet.of(LifecycleState.CONFIRMED);
        var current = new LinkedHashMap<UUID, TransactionPatternVersion>();
        for (var v : versionRepository.findLiveInStates(states)) {
            current.merge(v.getPattern().getId(), v,
                    (a, b) -> a.getState() == LifecycleState.CONFIRMED ? a : b.getState() == LifecycleState.CONFIRMED ? b : a);
        }
        var out = new ArrayList<TransactionPatternVersion>();
        for (var v : current.values()) {
            if (!caller.mayRead(v.getClassification())
                    || (domain != null && !v.getDomainCodes().contains(domain))
                    || (experience != null && !v.getExperienceRefs().contains(experience))
                    || (service != null && !v.getServiceRefs().contains(service))
                    || (text != null && !normalise(String.join(" ", v.getName(), v.getSummary(),
                    String.join(" ", v.getSeenIn()))).contains(text))) {
                continue;
            }
            out.add(initialized(v));
        }
        out.sort(Comparator.comparing((TransactionPatternVersion v) -> v.getState() != LifecycleState.CONFIRMED)
                .thenComparing(TransactionPatternVersion::getName, String.CASE_INSENSITIVE_ORDER));
        var result = out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("domain", domain == null ? "" : domain);
        detail.put("experience", experience == null ? "" : experience);
        detail.put("service", service == null ? "" : service);
        detail.put("returned", result.size());
        auditService.recordRead(caller, ACTION_LIST_READ, OBJECT_VERSION, null, null, null, detail);
        return result;
    }

    /** What waits for the caller's decision: proposed wordings over domains they hold authority over. */
    @Transactional(readOnly = true)
    public List<TransactionPatternVersion> listForReview(CallerIdentity caller) {
        var out = new ArrayList<TransactionPatternVersion>();
        if (!caller.mayReadProposals() || caller.isAgent()) {
            return out;
        }
        for (var v : versionRepository.findLiveInStates(EnumSet.of(LifecycleState.PROPOSED))) {
            if (caller.mayRead(v.getClassification()) && authorityService.canValidate(caller, v.getDomainCodes())) {
                out.add(initialized(v));
            }
        }
        return out;
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private TransactionPatternVersion persistProposal(TransactionPattern pattern, long version, Long supersedes,
                                                      ProposeTransactionPatternCommand c,
                                                      TransactionGovernance.Provenance provenance,
                                                      CallerIdentity caller, Instant now) {
        var candidate = versionRepository.save(new TransactionPatternVersion(pattern, version, supersedes, c,
                provenance.origin(), provenance.confidence(), caller.subject(), now));
        citations.cite(OBJECT_VERSION, candidate.getId(), pattern.getPublicId(), version, List.of(),
                c.evidence().quotes(), caller);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("domainCodes", c.domainCodes());
        detail.put("name", c.name());
        detail.put("classification", c.classification().name());
        detail.put("origin", provenance.origin().name());
        detail.put("originRef", c.originRef() == null ? "" : c.originRef());
        if (provenance.confidence() != null) {
            detail.put("confidence", provenance.confidence());
            detail.put("externalRef", c.externalRef());
        }
        detail.put("experienceRefs", c.experienceRefs());
        detail.put("serviceRefs", c.serviceRefs());
        detail.put("evidence", c.evidence().turns());
        detail.put("contentHash", candidate.getContentHash());
        auditService.recordAllowed(caller, ACTION_PROPOSED, OBJECT_VERSION, candidate.getId(), pattern.getPublicId(),
                version, detail);
        event(EventType.TRANSACTION_PATTERN_PROPOSED, candidate);
        return candidate;
    }

    /**
     * The withdrawal itself, for {@link #withdraw} and a supersession alike. A
     * supersession retires nothing: its correction is written next.
     */
    private Withdrawals.Withdrawn withdrawVersion(TransactionPattern pattern, TransactionPatternVersion candidate,
                                                  Withdrawals.PersonsWord word, Long supersededBy,
                                                  CallerIdentity caller) {
        var now = clock.instant();
        candidate.transitionTo(LifecycleState.WITHDRAWN);
        // ux_transaction_pattern_proposed is not deferrable: the withdrawn wording stands down before its correction.
        versionRepository.saveAndFlush(candidate);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.WITHDRAW,
                word.reason(), caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var retired = false;
        if (supersededBy == null && !pattern.isArchived() && versionRepository
                .findByPatternIdOrderByVersionDesc(pattern.getId()).stream()
                .noneMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED)) {
            pattern.recordArchive(caller.subject(), now, "Withdrawn: " + word.reason());
            retired = true;
        }
        var withdrawal = withdrawals.record(proposal(pattern, candidate), word, supersededBy);
        auditService.recordAllowed(caller, ACTION_WITHDRAWN, OBJECT_VERSION, candidate.getId(),
                pattern.getPublicId(), candidate.getVersion(), word.detail(supersededBy, retired));
        event(EventType.TRANSACTION_PATTERN_WITHDRAWN, candidate);
        return new Withdrawals.Withdrawn(pattern.getPublicId(), candidate.getVersion(), candidate.getState().name(),
                retired, withdrawal);
    }

    private Withdrawals.Proposal proposal(TransactionPattern pattern, TransactionPatternVersion v) {
        return new Withdrawals.Proposal(ProposalKind.TRANSACTION_PATTERN, pattern.getPublicId(), v.getVersion(),
                pattern.getId(), v.getState(), v.getProposedBy(), v.getProposedAt(), v.getOriginRef(), v.getName(),
                v.getDomainCodes(), v.getClassification());
    }

    private Proposed proposed(TransactionPatternVersion v, boolean created, boolean newVersion) {
        return new Proposed(v.getPattern().getPublicId(), v.getVersion(), v.getState().name(), created, newVersion,
                v.getOrigin().name(), v.getConfidence());
    }

    private void event(EventType type, TransactionPatternVersion v) {
        outboxRecorder.record(type, OutboxRecorder.AGGREGATE_TRANSACTION_PATTERN, v.getPattern().getId(),
                v.getPattern().getPublicId(), v.getVersion(), Map.of("state", v.getState().name(),
                        "domainCodes", v.getDomainCodes(), "contentHash", v.getContentHash()));
    }

    private static void requireLive(TransactionPattern pattern) {
        if (pattern.isArchived()) {
            throw new IllegalStateException("%s is retired: %s".formatted(pattern.getPublicId(),
                    pattern.getArchiveReason()));
        }
    }

    private static void requireProposed(TransactionPattern pattern, TransactionPatternVersion candidate) {
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("%s version %d is %s, not PROPOSED."
                    .formatted(pattern.getPublicId(), candidate.getVersion(), candidate.getState()));
        }
    }

    private static boolean versionVisible(TransactionPatternVersion v, CallerIdentity caller) {
        return caller.mayRead(v.getClassification())
                && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    private boolean isVisible(TransactionPattern pattern, CallerIdentity caller) {
        var all = versionRepository.findByPatternIdOrderByVersionDesc(pattern.getId());
        if (all.isEmpty()) {
            return false;
        }
        var current = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(all.getFirst());
        return caller.mayRead(current.getClassification()) && all.stream().anyMatch(v -> versionVisible(v, caller));
    }

    private List<TransactionPatternVersion> visibleVersions(TransactionPattern pattern, CallerIdentity caller) {
        return versionRepository.findByPatternIdOrderByVersionDesc(pattern.getId()).stream()
                .filter(v -> versionVisible(v, caller)).toList();
    }

    private TransactionPattern requireVisiblePattern(String ref, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading transaction patterns takes the %s scope."
                    .formatted(CallerIdentity.SCOPE_READ));
        }
        return Optional.ofNullable(ref).filter(r -> !r.isBlank())
                .flatMap(r -> patternRepository.findByPublicId(r.strip().toUpperCase(java.util.Locale.ROOT)))
                .filter(p -> isVisible(p, caller))
                .orElseThrow(() -> new TransactionNotFoundException(ref));
    }

    private TransactionPatternVersion requireVisibleVersion(String ref, long version, CallerIdentity caller) {
        var pattern = requireVisiblePattern(ref, caller);
        return versionRepository.findByPatternIdAndVersion(pattern.getId(), version)
                .filter(v -> versionVisible(v, caller))
                .orElseThrow(() -> new TransactionNotFoundException(ref, version));
    }

    private static String lower(String s) {
        return s == null || s.isBlank() ? null : s.strip().toLowerCase(java.util.Locale.ROOT);
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(java.util.Locale.ROOT);
    }

    // detach-safe results (open-in-view is off)
    private TransactionPatternVersion initialized(TransactionPatternVersion v) {
        Hibernate.initialize(v.getPattern());
        return v;
    }
}
