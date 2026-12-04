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
import java.util.Optional;
import java.util.UUID;

/**
 * The service register: the one place services ({@code SVC-}) are written and
 * read (ADR-070). Its contract is {@link TransactionPatternRegister}'s, applied
 * to a service: identity is the domain plus the name in its normal form; anyone
 * holding {@code edrak.propose} proposes (Nawaar with its experts as AGENT, a
 * person as PERSON, Helix's suggestions as EXTERNAL_AGENT at 0.5); the
 * {@code COMP-} and every {@code EXP-} it names must exist; a person with
 * validate authority over its domain decides, never an agent; every act is
 * audited, validated and evented in its transaction.
 */
@Service
public class ServiceRegister {

    public static final String OBJECT_VERSION = "SERVICE_VERSION";

    public static final String ACTION_PROPOSED = "SERVICE_PROPOSED";
    public static final String ACTION_CONFIRMED = "SERVICE_CONFIRMED";
    public static final String ACTION_SUPERSEDED = "SERVICE_SUPERSEDED";
    public static final String ACTION_REJECTED = "SERVICE_REJECTED";
    public static final String ACTION_WITHDRAWN = "SERVICE_WITHDRAWN";
    public static final String ACTION_READ = "SERVICE_READ";
    public static final String ACTION_LIST_READ = "SERVICES_READ";

    private static final String NOUN = "service";
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    /** What was put on the record; as {@link TransactionPatternRegister.Proposed}. */
    public record Proposed(String ref, long version, String state, boolean created, boolean newVersion,
                           String origin, BigDecimal confidence, List<String> capabilityWarnings) {

        public Proposed(String ref, long version, String state, boolean created, boolean newVersion, String origin,
                        BigDecimal confidence) {
            this(ref, version, state, created, newVersion, origin, confidence, List.of());
        }
    }

    /** What a listing narrows to. Every field is optional; {@code text} matches the name and description. */
    public record Filter(String domainCode, String experienceRef, String componentRef, String text, Integer limit) {
    }

    private final BusinessServiceRepository serviceRepository;
    private final BusinessServiceVersionRepository versionRepository;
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

    public ServiceRegister(BusinessServiceRepository serviceRepository,
                           BusinessServiceVersionRepository versionRepository,
                           ValidationRecordRepository validationRepository, AuthorityService authorityService,
                           DomainGuard domainGuard, CitationService citations, AuditService auditService,
                           OutboxRecorder outboxRecorder, PublicIdSequence publicIds,
                           TransactionGovernance governance, Withdrawals withdrawals, Clock clock) {
        this.serviceRepository = serviceRepository;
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

    // =========================================================================
    // writes
    // =========================================================================

    /** Puts a service on the record as PROPOSED, or finds the one holding its identity. Nothing here confirms. */
    @Transactional
    public Proposed propose(ProposeServiceCommand c, CallerIdentity caller) {
        return propose(c, null, caller);
    }

    /**
     * As {@link #propose(ProposeServiceCommand, CallerIdentity)}, and, with
     * {@code supersedes}, the correction in one step (ADR-081, decision 2):
     * the pending version named is withdrawn on the person's words and this
     * wording becomes the next version, recording the one it superseded.
     * Both in this transaction, or neither.
     */
    @Transactional
    public Proposed propose(ProposeServiceCommand c, Supersedes supersedes, CallerIdentity caller) {
        governance.requireProposeScope(caller, ACTION_PROPOSED, OBJECT_VERSION, null);
        var provenance = governance.resolveOrigin(c.origin(), c.externalRef(), caller, ACTION_PROPOSED,
                OBJECT_VERSION);
        if (!caller.mayRead(c.classification())) {
            throw new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 422, "The classification "
                    + c.classification() + " is above this credential's clearance (" + caller.clearance() + ").",
                    "Lower the classification, or have someone cleared to it propose the service.");
        }
        domainGuard.requireGoverned(List.of(c.domainCode()));
        governance.requireComponent("componentRef", c.componentRef());
        governance.requireExperiences("experienceRefs", c.experienceRefs());
        var domain = c.domainCode();
        var normalized = TransactionPatternRegister.normalise(c.name());
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("A service needs a name with words in it.");
        }
        governance.lockIdentity("service:" + domain + ":" + normalized);

        var now = clock.instant();
        var existing = serviceRepository.findLive(domain, normalized);
        if (existing.isEmpty()) {
            if (supersedes != null) {
                throw Supersedes.notPending(c.name(), supersedes.version(),
                        "no live service in " + domain + " is called «" + c.name() + "»");
            }
            var service = serviceRepository.save(new BusinessService(publicIds.nextServicePublicId(), domain,
                    normalized, caller.subject(), now));
            return proposed(persistProposal(service, 1L, null, c, provenance, caller, now), true, true);
        }
        var service = existing.get();
        var all = versionRepository.findByServiceIdOrderByVersionDesc(service.getId());
        var hash = ContentHash.sha256Hex(BusinessServiceVersion.canonicalContent(domain, c));
        var pending = all.stream().filter(v -> v.getState() == LifecycleState.PROPOSED).findFirst();
        if (supersedes != null) {
            var named = supersedes.requireFor(service.getPublicId());
            var replaced = all.stream().filter(v -> v.getVersion() == named).findFirst()
                    .orElseThrow(() -> Supersedes.notPending(service.getPublicId(), named,
                            service.getPublicId() + " has no version " + named));
            if (replaced.getState() == LifecycleState.PROPOSED && replaced.getContentHash().equals(hash)) {
                return proposed(replaced, false, false);
            }
            var next = all.getFirst().getVersion() + 1;
            var word = withdrawals.require(proposal(service, replaced), new Withdrawals.Request(c.originRef(),
                    Supersedes.reason(next), supersedes.sourceQuotes()), caller);
            withdrawVersion(service, replaced, word, next, caller);
            return proposed(persistProposal(service, next, named, c, provenance, caller, now), false, true);
        }
        if (pending.isPresent()) {
            if (pending.get().getContentHash().equals(hash)) {
                return proposed(pending.get(), false, false);
            }
            throw new RefusedException("SERVICE_PENDING", 409, service.getPublicId() + " version "
                    + pending.get().getVersion() + " already waits for a person's decision; one pending wording "
                    + "per service.", "Let the authority over " + domain + " decide it first; when the person "
                    + "corrected it, propose the correction with supersedes {version: " + pending.get().getVersion()
                    + ", sourceQuotes} quoting them; or propose a service with a different name. Nothing was "
                    + "recorded.", "supersedes");
        }
        var confirmed = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst();
        if (confirmed.isPresent() && confirmed.get().getContentHash().equals(hash)) {
            return proposed(confirmed.get(), false, false);
        }
        var next = all.isEmpty() ? 1L : all.getFirst().getVersion() + 1;
        return proposed(persistProposal(service, next, confirmed.map(BusinessServiceVersion::getVersion).orElse(null),
                c, provenance, caller, now), false, true);
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, BusinessServiceVersion candidate, String publicId) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, OBJECT_VERSION, candidate.getId(), publicId, candidate.getVersion(),
                    candidate.getProposedBy(), java.util.Collections.singletonList(candidate.getService().getDomainCode()));
        }
    }

    /** PROPOSED → CONFIRMED; the previous CONFIRMED wording, if any, is SUPERSEDED. */
    @Transactional
    public BusinessServiceVersion confirm(String ref, long version, String reason, boolean acceptUnresolvedEvidence,
                                          CallerIdentity caller) {
        var candidate = requireVisibleVersion(ref, version, caller);
        var service = governance.lock(candidate.getService());
        var areas = List.of(service.getDomainCode());
        governance.requireDecider(caller, NOUN, ACTION_CONFIRMED, OBJECT_VERSION, candidate.getId(),
                service.getPublicId(), version, areas);
        refuseOwn(caller, ACTION_CONFIRMED, candidate, service.getPublicId());
        if (service.isArchived()) {
            throw new IllegalStateException("%s is retired: %s".formatted(service.getPublicId(),
                    service.getArchiveReason()));
        }
        requireProposed(service, candidate);
        // ADR-086: confirmed only naming capabilities ISC's register holds, or declared gaps (gap.<id>).
        if (capabilityStandings != null) {
            try {
                capabilityStandings.requireResolvable(candidate.getCapabilityRefs(),
                        service.getPublicId() + " v" + version);
            } catch (RefusedException refused) {
                auditService.recordDenied(caller, ACTION_CONFIRMED, OBJECT_VERSION, candidate.getId(),
                        service.getPublicId(), version, Map.of("reason", refused.code()));
                throw refused;
            }
        }
        var crossed = governance.requireResolvedEvidence(OBJECT_VERSION, candidate.getId(), service.getPublicId(),
                version, acceptUnresolvedEvidence, caller, ACTION_CONFIRMED, reason);
        var now = clock.instant();
        var level = authorityService.authorityLevelOf(caller);
        var detail = new HashMap<String, Object>();
        detail.put("reason", String.valueOf(reason));
        detail.put("domainCode", service.getDomainCode());
        detail.put("origin", candidate.getOrigin().name());
        if (crossed > 0) {
            detail.put("acceptedUnresolvedEvidence", crossed);
        }
        versionRepository.findByServiceIdAndState(service.getId(), LifecycleState.CONFIRMED).ifPresent(previous -> {
            previous.transitionTo(LifecycleState.SUPERSEDED);
            versionRepository.saveAndFlush(previous);
            validationRepository.save(new ValidationRecord(previous.getId(), OBJECT_VERSION,
                    ValidationDecision.SUPERSEDE, "Superseded by version %d.".formatted(version),
                    caller.subject(), caller.function(), level, now, CorrelationId.current()));
            auditService.recordAllowed(caller, ACTION_SUPERSEDED, OBJECT_VERSION, previous.getId(),
                    service.getPublicId(), previous.getVersion(), Map.of("supersededBy", version));
            event(EventType.SERVICE_SUPERSEDED, previous);
            detail.put("supersededVersion", previous.getVersion());
        });
        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.APPROVE,
                reason, caller.subject(), caller.function(), level, now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRMED, OBJECT_VERSION, candidate.getId(),
                service.getPublicId(), version, detail);
        event(EventType.SERVICE_CONFIRMED, candidate);
        return initialized(candidate);
    }

    /** PROPOSED → REJECTED, with a reason; a service with nothing left standing is retired. */
    @Transactional
    public BusinessServiceVersion reject(String ref, long version, String reason, CallerIdentity caller) {
        TransactionGovernance.requireReason(reason, "Rejecting a service");
        var candidate = requireVisibleVersion(ref, version, caller);
        var service = governance.lock(candidate.getService());
        governance.requireDecider(caller, NOUN, ACTION_REJECTED, OBJECT_VERSION, candidate.getId(),
                service.getPublicId(), version, List.of(service.getDomainCode()));
        refuseOwn(caller, ACTION_REJECTED, candidate, service.getPublicId());
        requireProposed(service, candidate);
        var now = clock.instant();
        candidate.recordRejection(caller.subject(), now, reason);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.REJECT,
                reason, caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var standing = versionRepository.findByServiceIdOrderByVersionDesc(service.getId()).stream()
                .anyMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason);
        if (!standing && !service.isArchived()) {
            service.recordArchive(caller.subject(), now, "Rejected: " + reason);
            detail.put("retired", true);
        }
        auditService.recordAllowed(caller, ACTION_REJECTED, OBJECT_VERSION, candidate.getId(),
                service.getPublicId(), version, detail);
        event(EventType.SERVICE_REJECTED, candidate);
        return initialized(candidate);
    }

    /**
     * PROPOSED → WITHDRAWN on the person's word (ADR-081, decision 1), as
     * {@link TransactionPatternRegister#withdraw} has it for a pattern: the
     * proposing agent, its session, the person's words after it; a service
     * left with nothing standing is retired. Not a judgement.
     */
    @Transactional
    public Withdrawals.Withdrawn withdraw(String ref, long version, Withdrawals.Request request,
                                          CallerIdentity caller) {
        var candidate = requireVisibleVersion(ref, version, caller);
        var service = governance.lock(candidate.getService());
        var word = withdrawals.require(proposal(service, candidate), request, caller);
        return withdrawVersion(service, candidate, word, null, caller);
    }

    // =========================================================================
    // reads
    // =========================================================================

    /** The version a reader sees: the CONFIRMED one, else the latest they may read. */
    @Transactional(readOnly = true)
    public BusinessServiceVersion require(String ref, CallerIdentity caller) {
        var service = requireVisibleService(ref, caller);
        var visible = visibleVersions(service, caller);
        var chosen = visible.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(visible.getFirst());
        auditService.recordRead(caller, ACTION_READ, OBJECT_VERSION, chosen.getId(), service.getPublicId(),
                chosen.getVersion(), Map.of("state", chosen.getState().name()));
        return initialized(chosen);
    }

    /** Every version of a service the caller may read, newest first. */
    @Transactional(readOnly = true)
    public List<BusinessServiceVersion> versions(String ref, CallerIdentity caller) {
        var service = requireVisibleService(ref, caller);
        var visible = visibleVersions(service, caller);
        visible.forEach(this::initialized);
        return visible;
    }

    /** One per live service: CONFIRMED else PROPOSED (to readers of proposals), confirmed first, clearance-filtered. */
    @Transactional(readOnly = true)
    public List<BusinessServiceVersion> recall(Filter filter, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading services takes the %s scope.".formatted(CallerIdentity.SCOPE_READ));
        }
        var f = filter == null ? new Filter(null, null, null, null, null) : filter;
        var domain = f.domainCode() == null || f.domainCode().isBlank() ? null
                : f.domainCode().strip().toLowerCase(Locale.ROOT);
        var experience = upper(f.experienceRef());
        var component = upper(f.componentRef());
        var text = f.text() == null || f.text().isBlank() ? null : TransactionPatternRegister.normalise(f.text());
        var limit = f.limit() == null || f.limit() < 1 ? DEFAULT_LIMIT : Math.min(f.limit(), MAX_LIMIT);
        var states = caller.mayReadProposals() ? EnumSet.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED)
                : EnumSet.of(LifecycleState.CONFIRMED);
        var current = new LinkedHashMap<UUID, BusinessServiceVersion>();
        for (var v : versionRepository.findLiveInStates(states)) {
            current.merge(v.getService().getId(), v,
                    (a, b) -> a.getState() == LifecycleState.CONFIRMED ? a : b.getState() == LifecycleState.CONFIRMED ? b : a);
        }
        var out = new ArrayList<BusinessServiceVersion>();
        for (var v : current.values()) {
            if (!caller.mayRead(v.getClassification())
                    || (domain != null && !domain.equals(v.getService().getDomainCode()))
                    || (experience != null && !v.getExperienceRefs().contains(experience))
                    || (component != null && !component.equals(v.getComponentRef()))
                    || (text != null && !TransactionPatternRegister.normalise(v.getName() + " "
                    + (v.getDescription() == null ? "" : v.getDescription())).contains(text))) {
                continue;
            }
            out.add(initialized(v));
        }
        out.sort(Comparator.comparing((BusinessServiceVersion v) -> v.getState() != LifecycleState.CONFIRMED)
                .thenComparing(BusinessServiceVersion::getName, String.CASE_INSENSITIVE_ORDER));
        var result = out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
        auditService.recordRead(caller, ACTION_LIST_READ, OBJECT_VERSION, null, null, null,
                Map.of("domain", domain == null ? "" : domain, "returned", result.size()));
        return result;
    }

    /** What waits for the caller's decision: proposed wordings over domains they hold authority over. */
    @Transactional(readOnly = true)
    public List<BusinessServiceVersion> listForReview(CallerIdentity caller) {
        var out = new ArrayList<BusinessServiceVersion>();
        if (!caller.mayReadProposals() || caller.isAgent()) {
            return out;
        }
        var decidable = new HashMap<String, Boolean>();
        for (var v : versionRepository.findLiveInStates(EnumSet.of(LifecycleState.PROPOSED))) {
            var domain = v.getService().getDomainCode();
            if (caller.mayRead(v.getClassification())
                    && decidable.computeIfAbsent(domain, d -> authorityService.canValidate(caller, List.of(d)))) {
                out.add(initialized(v));
            }
        }
        return out;
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private BusinessServiceVersion persistProposal(BusinessService service, long version, Long supersedes,
                                                   ProposeServiceCommand c, TransactionGovernance.Provenance provenance,
                                                   CallerIdentity caller, Instant now) {
        var candidate = versionRepository.save(new BusinessServiceVersion(service, version, supersedes, c,
                provenance.origin(), provenance.confidence(), caller.subject(), now));
        citations.cite(OBJECT_VERSION, candidate.getId(), service.getPublicId(), version, List.of(),
                c.evidence().quotes(), caller);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("domainCode", service.getDomainCode());
        detail.put("name", c.name());
        detail.put("classification", c.classification().name());
        detail.put("origin", provenance.origin().name());
        detail.put("originRef", c.originRef() == null ? "" : c.originRef());
        if (provenance.confidence() != null) {
            detail.put("confidence", provenance.confidence());
            detail.put("externalRef", c.externalRef());
        }
        detail.put("componentRef", c.componentRef() == null ? "" : c.componentRef());
        detail.put("experienceRefs", c.experienceRefs());
        detail.put("evidence", c.evidence().turns());
        detail.put("contentHash", candidate.getContentHash());
        auditService.recordAllowed(caller, ACTION_PROPOSED, OBJECT_VERSION, candidate.getId(), service.getPublicId(),
                version, detail);
        event(EventType.SERVICE_PROPOSED, candidate);
        return candidate;
    }

    /** The withdrawal itself; a supersession retires nothing, its correction is written next. */
    private Withdrawals.Withdrawn withdrawVersion(BusinessService service, BusinessServiceVersion candidate,
                                                  Withdrawals.PersonsWord word, Long supersededBy,
                                                  CallerIdentity caller) {
        var now = clock.instant();
        candidate.transitionTo(LifecycleState.WITHDRAWN);
        // ux_business_service_proposed is not deferrable: the withdrawn wording stands down before its correction.
        versionRepository.saveAndFlush(candidate);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_VERSION, ValidationDecision.WITHDRAW,
                word.reason(), caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var retired = false;
        if (supersededBy == null && !service.isArchived() && versionRepository
                .findByServiceIdOrderByVersionDesc(service.getId()).stream()
                .noneMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED)) {
            service.recordArchive(caller.subject(), now, "Withdrawn: " + word.reason());
            retired = true;
        }
        var withdrawal = withdrawals.record(proposal(service, candidate), word, supersededBy);
        auditService.recordAllowed(caller, ACTION_WITHDRAWN, OBJECT_VERSION, candidate.getId(),
                service.getPublicId(), candidate.getVersion(), word.detail(supersededBy, retired));
        event(EventType.SERVICE_WITHDRAWN, candidate);
        return new Withdrawals.Withdrawn(service.getPublicId(), candidate.getVersion(), candidate.getState().name(),
                retired, withdrawal);
    }

    private Withdrawals.Proposal proposal(BusinessService service, BusinessServiceVersion v) {
        return new Withdrawals.Proposal(ProposalKind.SERVICE, service.getPublicId(), v.getVersion(), service.getId(),
                v.getState(), v.getProposedBy(), v.getProposedAt(), v.getOriginRef(), v.getName(),
                List.of(service.getDomainCode()), v.getClassification());
    }

    private Proposed proposed(BusinessServiceVersion v, boolean created, boolean newVersion) {
        return new Proposed(v.getService().getPublicId(), v.getVersion(), v.getState().name(), created, newVersion,
                v.getOrigin().name(), v.getConfidence(),
                capabilityStandings == null ? List.of() : capabilityStandings.warnings(v.getCapabilityRefs()));
    }

    /** ADR-086: what ISC's register says about the capabilities a service names. */
    private com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityStandings(com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings) {
        this.capabilityStandings = capabilityStandings;
    }

    private void event(EventType type, BusinessServiceVersion v) {
        outboxRecorder.record(type, OutboxRecorder.AGGREGATE_SERVICE, v.getService().getId(),
                v.getService().getPublicId(), v.getVersion(), Map.of("state", v.getState().name(),
                        "domainCode", v.getService().getDomainCode(), "contentHash", v.getContentHash()));
    }

    private static void requireProposed(BusinessService service, BusinessServiceVersion candidate) {
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("%s version %d is %s, not PROPOSED."
                    .formatted(service.getPublicId(), candidate.getVersion(), candidate.getState()));
        }
    }

    private static boolean versionVisible(BusinessServiceVersion v, CallerIdentity caller) {
        return caller.mayRead(v.getClassification())
                && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    private boolean isVisible(BusinessService service, CallerIdentity caller) {
        var all = versionRepository.findByServiceIdOrderByVersionDesc(service.getId());
        if (all.isEmpty()) {
            return false;
        }
        var current = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(all.getFirst());
        return caller.mayRead(current.getClassification()) && all.stream().anyMatch(v -> versionVisible(v, caller));
    }

    private List<BusinessServiceVersion> visibleVersions(BusinessService service, CallerIdentity caller) {
        return versionRepository.findByServiceIdOrderByVersionDesc(service.getId()).stream()
                .filter(v -> versionVisible(v, caller)).toList();
    }

    private BusinessService requireVisibleService(String ref, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading services takes the %s scope.".formatted(CallerIdentity.SCOPE_READ));
        }
        return Optional.ofNullable(ref).filter(r -> !r.isBlank())
                .flatMap(r -> serviceRepository.findByPublicId(r.strip().toUpperCase(Locale.ROOT)))
                .filter(s -> isVisible(s, caller))
                .orElseThrow(() -> new TransactionNotFoundException(ref));
    }

    private BusinessServiceVersion requireVisibleVersion(String ref, long version, CallerIdentity caller) {
        var service = requireVisibleService(ref, caller);
        return versionRepository.findByServiceIdAndVersion(service.getId(), version)
                .filter(v -> versionVisible(v, caller))
                .orElseThrow(() -> new TransactionNotFoundException(ref, version));
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    // detach-safe results (open-in-view is off)
    private BusinessServiceVersion initialized(BusinessServiceVersion v) {
        Hibernate.initialize(v.getService());
        return v;
    }
}
