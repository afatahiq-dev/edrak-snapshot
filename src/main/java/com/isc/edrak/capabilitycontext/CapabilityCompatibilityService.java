package com.isc.edrak.capabilitycontext;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Declaring and finding what composes with what (CC-8).
 *
 * <p>No version chain, unlike a persona or an outcome definition. There is no
 * field on a compatibility claim to revise: it either holds or it does not, and
 * a changed judgement means the enterprise was wrong or the world moved. Either
 * way that is a new declaration standing the old one down, which is why the
 * identity here is the pair rather than a row with versions hanging off it.
 */
@Service
public class CapabilityCompatibilityService {

    static final String ACTION_DECLARE = "COMPATIBILITY_DECLARED";
    static final String ACTION_CONFIRM = "COMPATIBILITY_CONFIRMED";
    static final String ACTION_REJECT = "COMPATIBILITY_REJECTED";
    static final String ACTION_SUPERSEDE = "COMPATIBILITY_SUPERSEDED";
    static final String OBJECT_COMPATIBILITY = "CAPABILITY_COMPATIBILITY";

    private final CapabilityCompatibilityRepository repository;
    private final CapabilityReferenceRepository capabilityRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public CapabilityCompatibilityService(CapabilityCompatibilityRepository repository,
                                          CapabilityReferenceRepository capabilityRepository,
                                          ValidationRecordRepository validationRepository,
                                          AuthorityService authorityService,
                                          AuditService auditService,
                                          PublicIdSequence publicIdSequence,
                                          Clock clock) {
        this.repository = repository;
        this.capabilityRepository = capabilityRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    @Transactional
    public CapabilityCompatibility declare(DeclareCompatibilityCommand command,
                                           CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_DECLARE, OBJECT_COMPATIBILITY,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }

        var first = resolve(command.firstCapability());
        var second = resolve(command.secondCapability());
        if (first.getId().equals(second.getId())) {
            throw new IllegalArgumentException(
                    "'%s' and '%s' are the same capability."
                            .formatted(command.firstCapability(), command.secondCapability()));
        }

        // Ordered here, once, so the symmetry invariant is established rather
        // than trusted at every call site. By registry id rather than UUID,
        // because an operator reading the row can then tell which way round it
        // was normalised without joining anything.
        var ordered = first.getRegistryId().compareTo(second.getRegistryId()) <= 0
                ? new CapabilityReference[] {first, second}
                : new CapabilityReference[] {second, first};

        repository.findByPairAndState(ordered[0].getId(), ordered[1].getId(),
                        LifecycleState.PROPOSED)
                .ifPresent(pending -> {
                    throw new IllegalArgumentException(
                            ("%s already carries an unresolved declaration about these two. "
                                    + "Confirm or reject it before proposing another, or the "
                                    + "two proposals become a queue nobody is reading.")
                                    .formatted(pending.getPublicId()));
                });

        var declaration = repository.save(new CapabilityCompatibility(
                publicIdSequence.nextCompatibilityPublicId(), ordered[0], ordered[1],
                command, caller.subject(), clock.instant()));

        var detail = new LinkedHashMap<String, Object>();
        detail.put("left", ordered[0].getRegistryId());
        detail.put("right", ordered[1].getRegistryId());
        detail.put("kind", command.kind().name());
        detail.put("reason", command.reason());
        auditService.recordAllowed(caller, ACTION_DECLARE, OBJECT_COMPATIBILITY,
                declaration.getId(), declaration.getPublicId(), null, detail);
        return declaration;
    }

    /**
     * Makes a declaration the enterprise's answer, standing down whatever it
     * previously held about the same pair.
     */
    @Transactional
    public CapabilityCompatibility confirm(String publicId, String reason, CallerIdentity caller) {
        var candidate = require(publicId);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);

        var now = clock.instant();
        repository.findByPairAndState(candidate.getLeft().getId(), candidate.getRight().getId(),
                        LifecycleState.CONFIRMED)
                .ifPresent(previous -> {
                    previous.transitionTo(LifecycleState.SUPERSEDED);
                    // ux_compatibility_confirmed is not deferrable, so the
                    // incumbent stands down in the database before its
                    // successor arrives.
                    repository.saveAndFlush(previous);
                    auditService.recordAllowed(caller, ACTION_SUPERSEDE, OBJECT_COMPATIBILITY,
                            previous.getId(), previous.getPublicId(), null,
                            Map.of("supersededBy", publicId,
                                    "previousKind", previous.getKind().name()));
                });

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_COMPATIBILITY, ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRM, OBJECT_COMPATIBILITY,
                candidate.getId(), publicId, null,
                Map.of("kind", candidate.getKind().name(), "reason", String.valueOf(reason)));
        return candidate;
    }

    @Transactional
    public CapabilityCompatibility reject(String publicId, String reason, CallerIdentity caller) {
        var candidate = require(publicId);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_COMPATIBILITY, ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_COMPATIBILITY,
                candidate.getId(), publicId, null, Map.of("reason", String.valueOf(reason)));
        return candidate;
    }

    /**
     * Confirmed declarations among a set of capabilities.
     *
     * <p>What the EAL validator asks. Both ends must be in the set: a
     * declaration with one foot outside the assembly says nothing about whether
     * these particular steps compose.
     */
    @Transactional(readOnly = true)
    public List<CapabilityCompatibility> confirmedWithin(Collection<UUID> capabilityIds) {
        if (capabilityIds == null || capabilityIds.size() < 2) {
            return List.of();
        }
        return repository.findConfirmedWithin(capabilityIds);
    }

    /** Everything the enterprise holds about composing one capability. */
    @Transactional(readOnly = true)
    public List<CapabilityCompatibility> confirmedFor(String capabilityRef) {
        return repository.findConfirmedFor(resolve(capabilityRef).getId());
    }

    @Transactional(readOnly = true)
    public List<CapabilityCompatibility> confirmed() {
        return repository.findByStateOrderByPublicIdAsc(LifecycleState.CONFIRMED);
    }

    @Transactional(readOnly = true)
    public CapabilityCompatibility require(String publicId) {
        return repository.findByPublicId(publicId)
                .orElseThrow(() -> new CompatibilityNotFoundException(publicId));
    }

    private CapabilityReference resolve(String reference) {
        return capabilityRepository.findByRegistryId(reference)
                .or(() -> capabilityRepository.findByPublicId(reference))
                .orElseThrow(() -> new CapabilityNotFoundException(reference));
    }

    private void requireValidationAuthority(CallerIdentity caller, CapabilityCompatibility subject,
                                            String action) {
        if (authorityService.canValidate(caller, subject.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_COMPATIBILITY,
                subject.getId(), subject.getPublicId(), null,
                Map.of("function", String.valueOf(caller.function()),
                        "domains", subject.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may declare what they observed about two capabilities but "
                            + "never confirm it (agent-write-mode is PROPOSE_ONLY). An "
                            + "incompatibility nobody reviewed stops designs being proposed, "
                            + "and nothing breaks to say so.");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), subject.getDomainCodes()));
    }
}
