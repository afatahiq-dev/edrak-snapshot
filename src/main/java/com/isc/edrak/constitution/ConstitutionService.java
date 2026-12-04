package com.isc.edrak.constitution;

import com.isc.edrak.common.Classification;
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
 * The ISC Experience Constitution as governed memory (specification section 13).
 *
 * <p>Principles are proposed and confirmed like any other governed object. That
 * is not ceremony: an agent told "you violated Identity First" needs to be able
 * to fetch the principle, read the interpretation it was judged against, and see
 * who made that the standard and when. None of that is possible for a rule
 * living in a system prompt.
 *
 * <p>Confirming a principle is deliberately harder than confirming knowledge —
 * it takes authority over the {@code constitution} domain, which no ordinary
 * domain validator holds. A principle that any domain owner could rewrite would
 * not be a constitution.
 */
@Service
public class ConstitutionService {

    /**
     * The domain a caller must hold authority over to change the Constitution.
     * Separate from every business domain on purpose: authority over merchant
     * knowledge is not authority over the standard all experiences answer to.
     */
    public static final String CONSTITUTION_DOMAIN = "constitution";

    /**
     * The domain a caller must hold authority over to change the Operating
     * Constitution, EOC-001 (V073, decision D-1). Its own scope for the same
     * reason {@link #CONSTITUTION_DOMAIN} is: authority over what a good
     * experience is is not authority over how agents behave in sessions.
     */
    public static final String OPERATING_DOMAIN = "operating";

    /**
     * The domain a caller must hold CONFIRM authority over to confirm a vision
     * statement (ADR-068, V086): an executive function is granted it through
     * /api/v1/authority. Its own domain for the reason the other two are: the
     * authority to say what higher management wants is not the authority to
     * say what a good experience is.
     */
    public static final String VISION_DOMAIN = "vision";

    /** The ISC Experience Constitution: every principle before V073. */
    public static final String SCOPE_EXPERIENCE = "experience";

    /** EOC-001, the Operating Constitution (BAIP-001 B1). */
    public static final String SCOPE_OPERATING = "operating";

    /** Higher management's vision statements (ADR-068, V086). */
    public static final String SCOPE_VISION = "vision";

    private static final java.util.regex.Pattern AREA = java.util.regex.Pattern.compile("^[a-z0-9][a-z0-9_.-]{0,63}$");

    private static final java.util.regex.Pattern EDITION = java.util.regex.Pattern.compile("^[0-9]{1,4}\\.[0-9]{1,4}$");

    static final String ACTION_PROPOSE = "PRINCIPLE_PROPOSED";
    static final String ACTION_CONFIRM = "PRINCIPLE_CONFIRMED";
    static final String ACTION_REJECT = "PRINCIPLE_REJECTED";
    static final String ACTION_SUPERSEDE = "PRINCIPLE_SUPERSEDED";

    private final ConstitutionPrincipleRepository principleRepository;
    private final ConstitutionVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;
    private final ConstitutionInForce inForce;
    private final int enactmentNoticeDays;

    public ConstitutionService(ConstitutionPrincipleRepository principleRepository,
                               ConstitutionVersionRepository versionRepository,
                               ValidationRecordRepository validationRepository,
                               AuthorityService authorityService,
                               AuditService auditService,
                               OutboxRecorder outboxRecorder,
                               PublicIdSequence publicIdSequence,
                               Clock clock,
                               ConstitutionInForce inForce,
                               @org.springframework.beans.factory.annotation.Value(
                                       "${edrak.constitution.enactment-notice-days:7}") int enactmentNoticeDays) {
        if (enactmentNoticeDays < 0) {
            throw new IllegalArgumentException("edrak.constitution.enactment-notice-days is a number of days, 0 or "
                    + "more; got " + enactmentNoticeDays + ".");
        }
        this.principleRepository = principleRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
        this.inForce = inForce;
        this.enactmentNoticeDays = enactmentNoticeDays;
    }

    @Transactional
    public ConstitutionVersion propose(ProposePrincipleCommand command, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE,
                    AuditService.OBJECT_PRINCIPLE_VERSION, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var scope = command.scope();
        if (!SCOPE_EXPERIENCE.equals(scope) && !SCOPE_OPERATING.equals(scope) && !SCOPE_VISION.equals(scope)) {
            throw new IllegalArgumentException("scope must be '%s', '%s' or '%s'; got '%s'."
                    .formatted(SCOPE_EXPERIENCE, SCOPE_OPERATING, SCOPE_VISION, scope));
        }
        var appliesTo = appliesTo(command);
        var expectsFacets = expectsFacets(command);
        if (SCOPE_OPERATING.equals(scope)
                && (command.edition() == null || !EDITION.matcher(command.edition()).matches())) {
            throw new IllegalArgumentException("An article of the Operating Constitution names the edition it was "
                    + "written for, as major.minor (e.g. \"1.0\"); got '" + command.edition() + "'.");
        }
        var now = clock.instant();
        var principle = principleRepository.findByCode(command.code())
                .orElseGet(() -> principleRepository.save(new ConstitutionPrinciple(
                        publicIdSequence.nextPrinciplePublicId(), command.code(), scope,
                        caller.subject(), now)));
        if (!principle.getScope().equals(scope)) {
            throw new IllegalArgumentException("Principle '%s' belongs to the %s constitution; a principle does not "
                    .formatted(command.code(), principle.getScope())
                    + "move between constitutions. Propose it under a new code.");
        }

        var nextVersion = versionRepository.highestVersion(principle.getId()) + 1;
        var incumbent = versionRepository
                .findByPrincipleIdAndState(principle.getId(), LifecycleState.CONFIRMED)
                .map(ConstitutionVersion::getVersion)
                .orElse(null);

        var saved = versionRepository.save(new ConstitutionVersion(
                principle, nextVersion, command.title(), command.interpretation(),
                command.normativeTest(), command.antiPatterns(),
                command.classification() == null ? Classification.INTERNAL : command.classification(),
                command.ownerFunction(), command.effectiveFrom(), incumbent,
                SCOPE_OPERATING.equals(scope) ? command.edition() : null, appliesTo, expectsFacets,
                caller.subject(), now));

        auditService.recordAllowed(caller, ACTION_PROPOSE, AuditService.OBJECT_PRINCIPLE_VERSION,
                saved.getId(), principle.getPublicId(), nextVersion,
                Map.of("code", principle.getCode(), "scope", scope));
        return saved;
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, ConstitutionVersion candidate) {
        if (ownProposals != null && !enacts(caller, candidate)) {
            ownProposals.refuseOwn(caller, action, AuditService.OBJECT_PRINCIPLE_VERSION, candidate.getId(),
                    candidate.getPrinciple().getPublicId(), candidate.getVersion(), candidate.getCreatedBy());
        }
    }

    /**
     * Whether this caller's decision on this version is the owner's enactment (ADR-095 ruling 2, approved by the
     * owner 2 November 2026): "The owner's amendments to principles, EOC-001 and vision are enacted, not proposed to a
     * peer. They are exempt from the own-proposal rule, but published with a 7-day notice before taking effect." The
     * owner is whoever holds a live CONFIRM grant of the CONSTITUTIONAL form over the constitution's domain
     * ({@code constitution}, {@code operating} or {@code vision}; {@code *} covers all three). Anyone else decides as
     * before: the own-proposal rule applies and a confirmation takes effect as proposed.
     */
    private boolean enacts(CallerIdentity caller, ConstitutionVersion candidate) {
        return authorityService.holdsForm(caller, com.isc.edrak.governance.AuthorityForm.CONSTITUTIONAL,
                List.of(domainOf(candidate.getPrinciple().getScope())));
    }

    /** The notice an enactment is published with before it takes effect, in days (ADR-095 ruling 2). */
    public int enactmentNoticeDays() {
        return enactmentNoticeDays;
    }

    @Transactional
    public ConstitutionVersion confirm(String reference, long version, String reason,
                                       CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireConstitutionAuthority(caller, candidate, ACTION_CONFIRM);
        var enactment = enacts(caller, candidate);
        refuseOwn(caller, ACTION_CONFIRM, candidate);

        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var publicId = candidate.getPrinciple().getPublicId();
        if (enactment) {
            // Published now, in force after the notice; until then the version it supersedes governs
            // (ConstitutionInForce). Set before the previous version is closed, which closes the day before.
            candidate.enactFrom(today.plusDays(enactmentNoticeDays));
        }

        versionRepository.findByPrincipleIdAndState(
                candidate.getPrinciple().getId(), LifecycleState.CONFIRMED)
                .ifPresent(previous -> {
                    var supersededFrom = candidate.getEffectiveFrom() == null
                            ? today
                            : candidate.getEffectiveFrom().minusDays(1);
                    previous.markSuperseded(supersededFrom);
                    versionRepository.saveAndFlush(previous);
                    auditService.recordAllowed(caller, ACTION_SUPERSEDE,
                            AuditService.OBJECT_PRINCIPLE_VERSION, previous.getId(), publicId,
                            previous.getVersion(), Map.of("supersededBy", version));
                    recordProjectionEvent(EventType.PRINCIPLE_SUPERSEDED, previous, publicId);
                });

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_PRINCIPLE_VERSION,
                ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        var detail = new java.util.LinkedHashMap<String, Object>();
        detail.put("reason", String.valueOf(reason));
        if (enactment) {
            detail.put("enactment", true);
            detail.put("noticeDays", enactmentNoticeDays);
            detail.put("effectiveFrom", candidate.getEffectiveFrom().toString());
        }
        auditService.recordAllowed(caller, ACTION_CONFIRM, AuditService.OBJECT_PRINCIPLE_VERSION,
                candidate.getId(), publicId, version, detail);
        recordProjectionEvent(EventType.PRINCIPLE_CONFIRMED, candidate, publicId);
        return candidate;
    }

    @Transactional
    public ConstitutionVersion reject(String reference, long version, String reason,
                                      CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireConstitutionAuthority(caller, candidate, ACTION_REJECT);
        refuseOwn(caller, ACTION_REJECT, candidate);

        var now = clock.instant();
        var publicId = candidate.getPrinciple().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_PRINCIPLE_VERSION,
                ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_PRINCIPLE_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.PRINCIPLE_REJECTED, candidate, publicId);
        return candidate;
    }

    /**
     * Where a version applies (V086). A vision statement names its areas — domain codes, or {@code *} for all —
     * and the rule-checkable test it is held to: a vision nobody can check an opportunity against is a slogan, and
     * EdrakQi's constitutional gate reads it (ADR-068). The other constitutions apply everywhere and take no areas.
     */
    private static List<String> appliesTo(ProposePrincipleCommand command) {
        if (!SCOPE_VISION.equals(command.scope())) {
            if (!command.areas().isEmpty() && !command.areas().equals(List.of(ConstitutionVersion.ALL_AREAS))) {
                throw new IllegalArgumentException("Only a vision statement names areas; a principle of the %s "
                        .formatted(command.scope()) + "constitution applies everywhere.");
            }
            return List.of(ConstitutionVersion.ALL_AREAS);
        }
        if (command.normativeTest() == null || command.normativeTest().isBlank()) {
            throw new IllegalArgumentException("A vision statement carries a normative test: the rule an opportunity "
                    + "is checked against. Without one it cannot be held to anything.");
        }
        var areas = command.areas().isEmpty() ? List.of(ConstitutionVersion.ALL_AREAS) : command.areas();
        if (areas.contains(ConstitutionVersion.ALL_AREAS) && areas.size() > 1) {
            throw new IllegalArgumentException("A vision statement applies to every area ('*') or to named areas, "
                    + "not both.");
        }
        areas.stream().filter(area -> !ConstitutionVersion.ALL_AREAS.equals(area))
                .filter(area -> !AREA.matcher(area).matches())
                .findFirst().ifPresent(area -> {
                    throw new IllegalArgumentException("'%s' is not a domain code.".formatted(area));
                });
        return areas;
    }

    /**
     * The facets a vision statement's addressing evidence must carry (V108; vision statements §5, condition 3): each
     * an ECD-001 facet code, or the gate would wait for a tag nobody can write. Only a vision statement expects any.
     */
    private static List<String> expectsFacets(ProposePrincipleCommand command) {
        if (command.expectsFacets().isEmpty()) {
            return List.of();
        }
        if (!SCOPE_VISION.equals(command.scope())) {
            throw new IllegalArgumentException("Only a vision statement expects facets; a principle of the %s "
                    .formatted(command.scope()) + "constitution is not checked against tagged evidence.");
        }
        var unknown = command.expectsFacets().stream()
                .filter(f -> com.isc.edrak.review.ExperienceFacets.byCode(f) == null).toList();
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(("Not an ECD-001 facet: %s. A vision statement expects facets from: "
                    + "%s.").formatted(String.join(", ", unknown), String.join(", ",
                    com.isc.edrak.review.ExperienceFacets.ALL.stream()
                            .map(com.isc.edrak.review.ExperienceFacets.Facet::code).toList())));
        }
        return command.expectsFacets();
    }

    /**
     * The principles of one constitution in force, in code order (V073). Confirmed and in force differ while an
     * enactment is in its notice: the version it supersedes governs until then ({@link ConstitutionInForce}).
     */
    @Transactional(readOnly = true)
    public List<ConstitutionVersion> confirmedPrinciplesInScope(String scope) {
        return inForce.inScope(scope);
    }

    /** The ISC Experience Constitution as it currently stands, in force (MCP {@code get_constitution}). */
    @Transactional(readOnly = true)
    public List<ConstitutionVersion> confirmedPrinciples() {
        return inForce.inScope(SCOPE_EXPERIENCE);
    }

    /**
     * The principles an experience declares it answers to.
     *
     * <p>A code that names no confirmed principle is simply absent from the
     * result. Section 13 makes principles governed objects: citing one that was
     * never confirmed, or has since been retired, must not conjure it into
     * existence just because an experience mentioned it.
     */
    @Transactional(readOnly = true)
    public List<ConstitutionVersion> confirmedPrinciples(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        return inForce.experienceByCodes(codes);
    }

    /**
     * Principle versions awaiting a decision that this caller may see, oldest
     * first — what the Knowledge Office reviews.
     *
     * <p>Takes the caller because the list used to be gated on scope alone: a
     * proposer cleared for PUBLIC could read a RESTRICTED draft principle in
     * full, interpretation and normative test included, though the same caller
     * could not have read that principle once it was confirmed. A draft is not
     * less sensitive than what it becomes. So the gates are the ones proposed
     * knowledge already answers to: proposals at all only for a caller who may
     * read proposals, and then only what the caller is cleared for. What fails
     * either gate is omitted rather than refused, so the list never says that
     * something above the caller exists.
     */
    @Transactional(readOnly = true)
    public List<ConstitutionVersion> proposedPrinciples(CallerIdentity caller) {
        if (!caller.mayReadProposals()) {
            return List.of();
        }
        return versionRepository.findByStateWithPrinciple(LifecycleState.PROPOSED).stream()
                .filter(version -> caller.mayRead(version.getClassification()))
                .sorted(java.util.Comparator.comparing(ConstitutionVersion::getCreatedAt))
                .toList();
    }

    @Transactional(readOnly = true)
    public ConstitutionPrinciple require(String reference) {
        return principleRepository.findByPublicId(reference)
                .or(() -> principleRepository.findByCode(reference))
                .orElseThrow(() -> new PrincipleNotFoundException(reference));
    }

    private ConstitutionVersion requireVersion(String reference, long version) {
        var principle = require(reference);
        return versionRepository.findByPrincipleIdAndVersion(principle.getId(), version)
                .orElseThrow(() -> new PrincipleNotFoundException(
                        "%s version %d".formatted(reference, version)));
    }

    private void recordProjectionEvent(EventType eventType, ConstitutionVersion version,
                                       String publicId) {
        outboxRecorder.record(eventType, OutboxRecorder.AGGREGATE_PRINCIPLE,
                version.getPrinciple().getId(), publicId, version.getVersion(),
                Map.of("state", version.getState().name(),
                        "code", version.getPrinciple().getCode()));
    }

    /** The domain whose authority decides a principle of this constitution. */
    private static String domainOf(String scope) {
        return SCOPE_OPERATING.equals(scope) ? OPERATING_DOMAIN
                : SCOPE_VISION.equals(scope) ? VISION_DOMAIN : CONSTITUTION_DOMAIN;
    }

    private void requireConstitutionAuthority(CallerIdentity caller, ConstitutionVersion version,
                                              String action) {
        var domain = domainOf(version.getPrinciple().getScope());
        if (authorityService.canValidate(caller, List.of(domain))) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_PRINCIPLE_VERSION,
                version.getId(), version.getPrinciple().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose Constitution principles but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        // Parenthesised: .formatted binds to the last literal only, and until
        // V073 this refusal reached people with its %s placeholders unfilled.
        throw new NotAuthorizedException(
                ("Function %s holds no authority over the %s. Changing a principle "
                        + "takes authority over the '%s' domain, which is deliberately not "
                        + "granted with any business domain.")
                        .formatted(caller.function(),
                                OPERATING_DOMAIN.equals(domain) ? "Operating Constitution"
                                        : VISION_DOMAIN.equals(domain) ? "vision" : "Constitution", domain));
    }
}
