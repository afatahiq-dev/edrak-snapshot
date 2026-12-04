package com.isc.edrak.governance;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Authority read from canonical memory (CC-1, sections 2 and 6.1).
 *
 * <p>Replaces {@link ConfigAuthorityService} without changing the
 * {@link AuthorityService} contract, which is what the Sprint 1 backlog said
 * would happen and the reason the interface was worth having. No caller
 * changes; the seven aggregates that gate on authority do not know this moved.
 *
 * <p>Every decision is made <em>as of a date</em>. That is the substantive
 * difference from configuration: an assignment that has lapsed stops granting
 * authority on its own, and one that has not begun does not grant it early. A
 * confirmation attempted outside the window is refused for a reason the audit
 * trail can state — the authority was not in force — rather than looking
 * identical to a function that never held it.
 *
 * <p>Granting is itself an act of authority. Only a caller who already holds
 * wildcard authority may grant or revoke, which is why the root grant is seeded
 * by migration rather than issued by this service: authority has to start
 * somewhere, and a service that trusted its own configuration to bootstrap
 * itself would put the root of the governance model back where CC-1 took it
 * from.
 */
@Service
@Primary
public class PersistentAuthorityService implements AuthorityService {

    static final String ACTION_GRANT = "AUTHORITY_GRANTED";
    static final String ACTION_REVOKE = "AUTHORITY_REVOKED";
    static final String OBJECT_AUTHORITY = "AUTHORITY_ASSIGNMENT";

    private final AuthorityAssignmentRepository repository;
    private final GovernanceProperties properties;
    private final AuditService auditService;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public PersistentAuthorityService(AuthorityAssignmentRepository repository,
                                      GovernanceProperties properties,
                                      AuditService auditService,
                                      PublicIdSequence publicIdSequence,
                                      Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.auditService = auditService;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean canValidate(CallerIdentity caller, Collection<String> domainCodes) {
        // Unchanged from the configuration implementation, and deliberately so:
        // section 2's rule that an agent may never validate is not a property
        // of where the authority table lives.
        if (caller.isAgent() && properties.agentWriteMode() == AgentWriteMode.PROPOSE_ONLY) {
            return false;
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return false;
        }
        if (domainCodes == null || domainCodes.isEmpty()) {
            return false;
        }
        var grants = liveGrants(caller);
        if (grants.isEmpty()) {
            return false;
        }
        // Authority over every domain, not any of them: a claim spanning
        // several domains must not be confirmed by a function that owns one.
        return domainCodes.stream()
                .allMatch(domain -> grants.stream().anyMatch(grant -> grant.covers(domain)));
    }

    /**
     * The first reader of a grant's form (ADR-095 ruling 2): a person enacts a constitutional amendment only under a
     * live CONFIRM grant of the CONSTITUTIONAL form covering the constitution's domain. Never an agent, and never
     * without the validate scope, as {@link #canValidate}.
     */
    @Override
    @Transactional(readOnly = true)
    public boolean holdsForm(CallerIdentity caller, AuthorityForm form, Collection<String> domainCodes) {
        if (caller == null || caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                || domainCodes == null || domainCodes.isEmpty()) {
            return false;
        }
        var grants = liveGrants(caller).stream().filter(grant -> grant.getForm() == form).toList();
        return !grants.isEmpty() && coversAll(grants, domainCodes);
    }

    @Override
    @Transactional(readOnly = true)
    public int authorityLevelOf(CallerIdentity caller) {
        // The highest level the caller currently holds. A function with a
        // narrow high-authority grant and a broad low-authority one stamps the
        // level it actually exercised, which is the higher of the two.
        return liveGrants(caller).stream()
                .mapToInt(AuthorityAssignment::getAuthorityLevel)
                .max()
                .orElse(0);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> owningFunction(Collection<String> domainCodes) {
        if (domainCodes == null || domainCodes.isEmpty()) {
            return Optional.empty();
        }
        // Who should decide: a CONFIRM question. A function that merely owes
        // answers for a domain is not its owner.
        var live = repository.allLive(today()).stream()
                .filter(grant -> grant.getKind() == AuthorityKind.CONFIRM)
                .toList();
        var byFunction = new java.util.LinkedHashMap<String, List<AuthorityAssignment>>();
        live.forEach(grant -> byFunction
                .computeIfAbsent(grant.getFunctionCode(), key -> new java.util.ArrayList<>())
                .add(grant));

        // A function that names these domains outranks one holding the
        // wildcard: the knowledge office is the fallback owner, not the
        // default one, or every cross-domain claim would route past the
        // function that actually knows the subject.
        return byFunction.entrySet().stream()
                .filter(entry -> entry.getValue().stream().noneMatch(AuthorityAssignment::isWildcard))
                .filter(entry -> coversAll(entry.getValue(), domainCodes))
                .map(Map.Entry::getKey)
                .findFirst()
                .or(() -> byFunction.entrySet().stream()
                        .filter(entry -> coversAll(entry.getValue(), domainCodes))
                        .map(Map.Entry::getKey)
                        .findFirst());
    }

    /**
     * Grants authority. Requires the caller to hold the wildcard.
     *
     * <p>Narrower than "authority over the domain being granted", and
     * deliberately: a function able to grant its own domain to others could
     * widen the set of people who can confirm its own claims, which is the one
     * escalation this table exists to make visible.
     */
    @Transactional
    public AuthorityAssignment grant(GrantAuthorityCommand command, CallerIdentity caller) {
        requireRootAuthority(caller, ACTION_GRANT);

        var function = command.functionCode().trim().toUpperCase(java.util.Locale.ROOT);
        var domain = command.domainCode().trim().toLowerCase(java.util.Locale.ROOT);
        // Per kind, not per function and domain: the same function may both owe
        // answers about a domain and be the one who confirms them, and those are
        // two separate acts a human took for two separate reasons. What is still
        // refused is two live grants of the SAME kind and form, where the order
        // of two records would decide the answer. Different forms are separate
        // grants (ADR-050 amendment 1): the owner holds constitutional authority
        // over '*' and, until domain experts are named, a temporary knowledge
        // fallback over it too.
        repository.liveGrants(function, domain).stream()
                .filter(existing -> existing.getKind() == command.kind()
                        && existing.getForm() == command.form())
                .findFirst()
                .ifPresent(existing -> {
                    throw new IllegalArgumentException(
                            ("%s already holds live %s authority of the %s form over '%s' as "
                                    + "%s. Revoke it before granting again, so the change is a "
                                    + "recorded act rather than two grants whose order decides "
                                    + "the answer.")
                                    .formatted(function, command.kind(), command.form(), domain,
                                            existing.getPublicId()));
                });

        var now = clock.instant();
        var assignment = repository.save(new AuthorityAssignment(
                publicIdSequence.nextAuthorityPublicId(), command, caller.subject(), now));

        // A knowledge or decision grant without an end date is recorded as such
        // and not refused: Phase 1 of ADR-095 instruments, it does not enforce.
        auditService.recordAllowed(caller, ACTION_GRANT, OBJECT_AUTHORITY,
                assignment.getId(), assignment.getPublicId(), null,
                Map.of("function", function,
                        "domain", domain,
                        "kind", command.kind().name(),
                        "form", command.form().name(),
                        "endDateMissing", assignment.isMissingRequiredEndDate(),
                        "authorityLevel", command.authorityLevel(),
                        "effectiveFrom", String.valueOf(command.effectiveFrom()),
                        "effectiveTo", String.valueOf(command.effectiveTo()),
                        "reason", command.reason()));
        return assignment;
    }

    /** Closes a grant. History is kept: a revoked assignment is not deleted. */
    @Transactional
    public AuthorityAssignment revoke(String publicId, String reason, CallerIdentity caller) {
        requireRootAuthority(caller, ACTION_REVOKE);
        var assignment = repository.findByPublicId(publicId)
                .orElseThrow(() -> new AuthorityNotFoundException(publicId));

        assignment.revoke(caller.subject(), reason, clock.instant());
        auditService.recordAllowed(caller, ACTION_REVOKE, OBJECT_AUTHORITY,
                assignment.getId(), publicId, null,
                Map.of("function", assignment.getFunctionCode(),
                        "domain", assignment.getDomainCode(),
                        "reason", String.valueOf(reason)));
        return assignment;
    }

    /** Everything in force today, for an operator or a review. */
    @Transactional(readOnly = true)
    public List<AuthorityAssignment> liveAssignments() {
        return repository.allLive(today());
    }

    /** Every grant a function has ever held, revoked ones included. */
    @Transactional(readOnly = true)
    public List<AuthorityAssignment> historyFor(String functionCode) {
        return repository.findByFunctionCodeOrderByGrantedAtDesc(
                functionCode.trim().toUpperCase(java.util.Locale.ROOT));
    }

    /**
     * The caller's live grants — <strong>CONFIRM only</strong>.
     *
     * <p>Since 3 October a grant carries a kind, and SUPPLY means "owes answers
     * for this domain", not "may decide what is true about it". Filtering here
     * rather than at each call site is deliberate: every authority question a
     * caller can ask arrives through this method, so a SUPPLY grant cannot
     * confer the right to confirm by anybody forgetting to exclude it. Making a
     * business owner answerable for a question must never let them sign their
     * own answer.
     *
     * <p>Not filtered by form, on purpose (ADR-095 Phase 1 changes nothing about
     * who decides). Every form counts exactly as every grant counted before the
     * column existed. That leaves the owner with two live CONFIRM grants over
     * '*' (constitutional, and the temporary knowledge fallback V142 added), and
     * every reader here is indifferent to the duplicate: coverage is "any grant
     * covers", the level is the maximum, root is "any wildcard", and
     * {@link #owningFunction} groups by function.
     */
    private List<AuthorityAssignment> liveGrants(CallerIdentity caller) {
        if (caller.function() == null) {
            return List.of();
        }
        return repository.liveFor(
                        caller.function().trim().toUpperCase(java.util.Locale.ROOT), today())
                .stream()
                .filter(grant -> grant.getKind() == AuthorityKind.CONFIRM)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> answersFor(Collection<String> domainCodes) {
        if (domainCodes == null || domainCodes.isEmpty()) {
            return Optional.empty();
        }
        var supply = repository.allLive(today()).stream()
                .filter(grant -> grant.getKind() == AuthorityKind.SUPPLY)
                .toList();
        var byFunction = new java.util.LinkedHashMap<String, List<AuthorityAssignment>>();
        supply.forEach(grant -> byFunction
                .computeIfAbsent(grant.getFunctionCode(), key -> new java.util.ArrayList<>())
                .add(grant));

        // Named before wildcard, for the same reason as owningFunction: a
        // function made answerable for this subject outranks one made
        // answerable for everything, or every question routes to whoever was
        // put down as the catch-all and nobody who knows the subject sees it.
        return byFunction.entrySet().stream()
                .filter(entry -> entry.getValue().stream().noneMatch(AuthorityAssignment::isWildcard))
                .filter(entry -> coversAll(entry.getValue(), domainCodes))
                .map(java.util.Map.Entry::getKey)
                .findFirst()
                .or(() -> byFunction.entrySet().stream()
                        .filter(entry -> coversAll(entry.getValue(), domainCodes))
                        .map(java.util.Map.Entry::getKey)
                        .findFirst());
    }

    private static boolean coversAll(List<AuthorityAssignment> grants,
                                     Collection<String> domainCodes) {
        return domainCodes.stream()
                .allMatch(domain -> grants.stream().anyMatch(grant -> grant.covers(domain)));
    }

    /**
     * Whether the caller holds root authority: a person (never an agent) with
     * the validate scope and a live CONFIRM grant over every domain ({@code *}).
     * The test {@link #grant} applies, offered to the other acts that take the
     * same authority (ADR-068: confirming the aspect authority map).
     */
    @Transactional(readOnly = true)
    public boolean holdsRootAuthority(CallerIdentity caller) {
        return !caller.isAgent()
                && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                && liveGrants(caller).stream().anyMatch(AuthorityAssignment::isWildcard);
    }

    private void requireRootAuthority(CallerIdentity caller, String action) {
        if (holdsRootAuthority(caller)) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_AUTHORITY, null, null, null,
                Map.of("function", String.valueOf(caller.function()),
                       "actorType", caller.actorType().name()));
        throw new NotAuthorizedException(
                "Granting or revoking authority takes authority over every domain. Function %s "
                        .formatted(caller.function())
                        + "does not hold it, and a function able to grant its own domain could "
                        + "widen who confirms its own claims.");
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
