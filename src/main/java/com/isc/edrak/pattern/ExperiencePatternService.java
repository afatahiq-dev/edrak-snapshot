package com.isc.edrak.pattern;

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
import java.util.List;
import java.util.Map;

/**
 * Governed lifecycle for reusable patterns (specification section 12).
 *
 * <p>Governed for the same reason experiences are, with one added edge: a
 * pattern is a recommendation to reuse a shape, so an unreviewed one is advice
 * the enterprise never gave, propagated into every experience that follows it.
 */
@Service
public class ExperiencePatternService {

    static final String ACTION_PROPOSE = "PATTERN_PROPOSED";
    static final String ACTION_CONFIRM = "PATTERN_CONFIRMED";
    static final String ACTION_REJECT = "PATTERN_REJECTED";
    static final String ACTION_SUPERSEDE = "PATTERN_SUPERSEDED";

    private final ExperiencePatternRepository patternRepository;
    private final ExperiencePatternVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public ExperiencePatternService(ExperiencePatternRepository patternRepository,
                                    ExperiencePatternVersionRepository versionRepository,
                                    ValidationRecordRepository validationRepository,
                                    AuthorityService authorityService,
                                    AuditService auditService,
                                    OutboxRecorder outboxRecorder,
                                    PublicIdSequence publicIdSequence,
                                    Clock clock) {
        this.patternRepository = patternRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    @Transactional
    public ExperiencePatternVersion propose(ProposePatternCommand command, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE, AuditService.OBJECT_PATTERN_VERSION,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var now = clock.instant();
        var pattern = patternRepository.findByCode(command.code())
                .orElseGet(() -> patternRepository.save(new ExperiencePattern(
                        publicIdSequence.nextPatternPublicId(), command.code(),
                        caller.subject(), now)));

        var nextVersion = versionRepository.highestVersion(pattern.getId()) + 1;
        var incumbent = versionRepository
                .findByPatternIdAndState(pattern.getId(), LifecycleState.CONFIRMED)
                .map(ExperiencePatternVersion::getVersion)
                .orElse(null);

        var saved = versionRepository.save(new ExperiencePatternVersion(
                pattern, nextVersion, command, incumbent, caller.subject(), now));
        auditService.recordAllowed(caller, ACTION_PROPOSE, AuditService.OBJECT_PATTERN_VERSION,
                saved.getId(), pattern.getPublicId(), nextVersion,
                Map.of("code", pattern.getCode(), "domains", saved.getDomainCodes()));
        return saved;
    }

    @Transactional
    public ExperiencePatternVersion confirm(String reference, long version, String reason,
                                            CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);

        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var publicId = candidate.getPattern().getPublicId();

        versionRepository.findByPatternIdAndState(
                candidate.getPattern().getId(), LifecycleState.CONFIRMED)
                .ifPresent(previous -> {
                    var supersededFrom = candidate.getEffectiveFrom() == null
                            ? today
                            : candidate.getEffectiveFrom().minusDays(1);
                    previous.markSuperseded(supersededFrom);
                    versionRepository.saveAndFlush(previous);
                    auditService.recordAllowed(caller, ACTION_SUPERSEDE,
                            AuditService.OBJECT_PATTERN_VERSION, previous.getId(), publicId,
                            previous.getVersion(), Map.of("supersededBy", version));
                    recordProjectionEvent(EventType.PATTERN_SUPERSEDED, previous, publicId);
                });

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_PATTERN_VERSION,
                ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRM, AuditService.OBJECT_PATTERN_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.PATTERN_CONFIRMED, candidate, publicId);
        return candidate;
    }

    @Transactional
    public ExperiencePatternVersion reject(String reference, long version, String reason,
                                           CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);

        var now = clock.instant();
        var publicId = candidate.getPattern().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_PATTERN_VERSION,
                ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_PATTERN_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.PATTERN_REJECTED, candidate, publicId);
        return candidate;
    }

    /** The confirmed patterns an experience says it instantiates. */
    @Transactional(readOnly = true)
    public List<ExperiencePatternVersion> confirmedByCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        return versionRepository.findConfirmedByCodes(codes);
    }

    @Transactional(readOnly = true)
    public ExperiencePattern require(String reference) {
        return patternRepository.findByPublicId(reference)
                .or(() -> patternRepository.findByCode(reference))
                .orElseThrow(() -> new PatternNotFoundException(reference));
    }

    @Transactional(readOnly = true)
    public ExperiencePatternVersion requireConfirmed(String reference) {
        var pattern = require(reference);
        return versionRepository
                .findByPatternIdAndState(pattern.getId(), LifecycleState.CONFIRMED)
                .orElseThrow(() -> new PatternNotFoundException(
                        "%s (no confirmed version)".formatted(reference)));
    }

    private ExperiencePatternVersion requireVersion(String reference, long version) {
        var pattern = require(reference);
        return versionRepository.findByPatternIdAndVersion(pattern.getId(), version)
                .orElseThrow(() -> new PatternNotFoundException(
                        "%s version %d".formatted(reference, version)));
    }

    private void recordProjectionEvent(EventType eventType, ExperiencePatternVersion version,
                                       String publicId) {
        outboxRecorder.record(eventType, OutboxRecorder.AGGREGATE_PATTERN,
                version.getPattern().getId(), publicId, version.getVersion(),
                Map.of("state", version.getState().name(),
                        "code", version.getPattern().getCode()));
    }

    private void requireValidationAuthority(CallerIdentity caller, ExperiencePatternVersion version,
                                            String action) {
        if (authorityService.canValidate(caller, version.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_PATTERN_VERSION,
                version.getId(), version.getPattern().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()),
                        "domains", version.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose patterns but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), version.getDomainCodes()));
    }
}
