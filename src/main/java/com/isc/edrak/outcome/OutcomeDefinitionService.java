package com.isc.edrak.outcome;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Governed lifecycle for what a metric means (CC-3, sections 6.1 and 6.2).
 *
 * <p>Governed because of the target. What an experience is committing to is a
 * claim the business makes about itself — section 25 states several of them in
 * exactly this form — and until CC-3 it arrived in the episode payload, which
 * meant the thing being measured was asserting the standard it would be judged
 * against.
 */
@Service
public class OutcomeDefinitionService {

    static final String ACTION_PROPOSE = "OUTCOME_PROPOSED";
    static final String ACTION_CONFIRM = "OUTCOME_CONFIRMED";
    static final String ACTION_REJECT = "OUTCOME_REJECTED";
    static final String ACTION_SUPERSEDE = "OUTCOME_SUPERSEDED";

    private final OutcomeDefinitionRepository outcomeRepository;
    private final OutcomeDefinitionVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public OutcomeDefinitionService(OutcomeDefinitionRepository outcomeRepository,
                                    OutcomeDefinitionVersionRepository versionRepository,
                                    ValidationRecordRepository validationRepository,
                                    AuthorityService authorityService,
                                    AuditService auditService,
                                    OutboxRecorder outboxRecorder,
                                    PublicIdSequence publicIdSequence,
                                    Clock clock) {
        this.outcomeRepository = outcomeRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    @Transactional
    public OutcomeDefinitionVersion propose(ProposeOutcomeCommand command, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE, AuditService.OBJECT_OUTCOME_VERSION,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var now = clock.instant();
        var outcome = outcomeRepository.findByCode(command.code())
                .orElseGet(() -> outcomeRepository.save(new OutcomeDefinition(
                        publicIdSequence.nextOutcomePublicId(), command.code(),
                        caller.subject(), now)));

        var nextVersion = versionRepository.highestVersion(outcome.getId()) + 1;
        var incumbent = versionRepository
                .findByOutcomeIdAndState(outcome.getId(), LifecycleState.CONFIRMED)
                .map(OutcomeDefinitionVersion::getVersion)
                .orElse(null);

        var saved = versionRepository.save(new OutcomeDefinitionVersion(
                outcome, nextVersion, command, incumbent, caller.subject(), now));

        var detail = new LinkedHashMap<String, Object>();
        detail.put("code", outcome.getCode());
        detail.put("unit", saved.getUnit());
        detail.put("direction", saved.getDirection().name());
        detail.put("target", String.valueOf(saved.getTargetValue()));
        auditService.recordAllowed(caller, ACTION_PROPOSE, AuditService.OBJECT_OUTCOME_VERSION,
                saved.getId(), outcome.getPublicId(), nextVersion, detail);
        return saved;
    }

    @Transactional
    public OutcomeDefinitionVersion confirm(String reference, long version, String reason,
                                            CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);

        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var publicId = candidate.getOutcome().getPublicId();

        versionRepository.findByOutcomeIdAndState(
                        candidate.getOutcome().getId(), LifecycleState.CONFIRMED)
                .ifPresent(previous -> {
                    var supersededFrom = candidate.getEffectiveFrom() == null
                            ? today
                            : candidate.getEffectiveFrom().minusDays(1);
                    previous.markSuperseded(supersededFrom);
                    versionRepository.saveAndFlush(previous);
                    auditService.recordAllowed(caller, ACTION_SUPERSEDE,
                            AuditService.OBJECT_OUTCOME_VERSION, previous.getId(), publicId,
                            previous.getVersion(), Map.of("supersededBy", version));
                    recordProjectionEvent(EventType.OUTCOME_SUPERSEDED, previous, publicId);
                });

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_OUTCOME_VERSION,
                ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRM, AuditService.OBJECT_OUTCOME_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.OUTCOME_CONFIRMED, candidate, publicId);
        return candidate;
    }

    @Transactional
    public OutcomeDefinitionVersion reject(String reference, long version, String reason,
                                           CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);

        var now = clock.instant();
        var publicId = candidate.getOutcome().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_OUTCOME_VERSION,
                ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_OUTCOME_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.OUTCOME_REJECTED, candidate, publicId);
        return candidate;
    }

    @Transactional(readOnly = true)
    public int proposedCount() {
        return versionRepository.findByState(LifecycleState.PROPOSED).size();
    }

    /** Every metric the enterprise currently recognises. */
    @Transactional(readOnly = true)
    public List<OutcomeDefinitionVersion> confirmedOutcomes() {
        return versionRepository.findAllConfirmed();
    }

    /**
     * Resolves metric codes to their confirmed definitions.
     *
     * @throws UndefinedOutcomeException if any code names nothing confirmed
     */
    @Transactional(readOnly = true)
    public Map<String, OutcomeDefinitionVersion> resolveAll(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return Map.of();
        }
        var requested = new LinkedHashSet<>(codes);
        var resolved = new LinkedHashMap<String, OutcomeDefinitionVersion>();
        versionRepository.findConfirmedByCodes(List.copyOf(requested))
                .forEach(version -> resolved.put(version.getOutcome().getCode(), version));

        var missing = new ArrayList<String>();
        requested.stream().filter(code -> !resolved.containsKey(code)).forEach(missing::add);
        if (!missing.isEmpty()) {
            throw new UndefinedOutcomeException(missing);
        }
        return resolved;
    }

    @Transactional(readOnly = true)
    public OutcomeDefinition require(String reference) {
        return outcomeRepository.findByPublicId(reference)
                .or(() -> outcomeRepository.findByCode(reference))
                .orElseThrow(() -> new OutcomeNotFoundException(reference));
    }

    @Transactional(readOnly = true)
    public OutcomeDefinitionVersion requireConfirmed(String reference) {
        var outcome = require(reference);
        return versionRepository
                .findByOutcomeIdAndState(outcome.getId(), LifecycleState.CONFIRMED)
                .orElseThrow(() -> new OutcomeNotFoundException(
                        "%s (no confirmed version)".formatted(reference)));
    }

    /**
     * Every version, newest first.
     *
     * <p>Worth reading when a target moves: a measurement pins the version it
     * was judged against, so this is where "we changed what good looks like in
     * March" becomes visible rather than implicit in a shifting pass rate.
     */
    @Transactional(readOnly = true)
    public List<OutcomeDefinitionVersion> history(String reference) {
        return versionRepository.findByOutcomeIdOrderByVersionDesc(require(reference).getId());
    }

    private OutcomeDefinitionVersion requireVersion(String reference, long version) {
        var outcome = require(reference);
        return versionRepository.findByOutcomeIdAndVersion(outcome.getId(), version)
                .orElseThrow(() -> new OutcomeNotFoundException(reference, version));
    }

    private void recordProjectionEvent(EventType eventType, OutcomeDefinitionVersion version,
                                       String publicId) {
        outboxRecorder.record(eventType, OutboxRecorder.AGGREGATE_OUTCOME,
                version.getOutcome().getId(), publicId, version.getVersion(),
                Map.of("state", version.getState().name(),
                        "code", version.getOutcome().getCode()));
    }

    private void requireValidationAuthority(CallerIdentity caller, OutcomeDefinitionVersion version,
                                            String action) {
        if (authorityService.canValidate(caller, version.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_OUTCOME_VERSION,
                version.getId(), version.getOutcome().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()),
                        "domains", version.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose a metric but never set what it commits to "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), version.getDomainCodes()));
    }
}
