package com.isc.edrak.objective;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.constitution.OperatingConstitution;
import com.isc.edrak.domain.DomainGuard;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Interaction Objective's lifecycle (BAIP-001 §6.3, decision D-3, ADR-054).
 *
 * <h2>Who does what</h2>
 *
 * <table>
 *   <tr><th>Act</th><th>Who</th></tr>
 *   <tr><td>draft, or draft a new version</td><td>anyone who may propose: EdrakQi, a business agent, a person</td></tr>
 *   <tr><td>approve</td><td>a person (never an agent, never a template) with validate authority over the objective's domain</td></tr>
 *   <tr><td>abandon</td><td>the same person</td></tr>
 *   <tr><td>activate</td><td>the directed session that opens under it (BAIP-001 PR-B)</td></tr>
 *   <tr><td>met</td><td>the guard, when every exit criterion is decided MET</td></tr>
 * </table>
 *
 * <p>Approving is a governance act, so it is held to the rules every
 * confirmation is: the authority gate, a reason on the record, the audit, and a
 * denial audited when refused. Approval pins the Operating Constitution in
 * force, by edition and hash, beside the approval.
 */
@Service
public class ObjectiveService {

    static final String OBJECT_OBJECTIVE = "INTERACTION_OBJECTIVE";
    static final String ACTION_DRAFTED = "OBJECTIVE_DRAFTED";
    static final String ACTION_APPROVED = "OBJECTIVE_APPROVED";
    static final String ACTION_ABANDONED = "OBJECTIVE_ABANDONED";
    static final String ACTION_SUPERSEDED = "OBJECTIVE_SUPERSEDED";
    static final String ACTION_ACTIVATED = "OBJECTIVE_ACTIVATED";
    static final String ACTION_MET = "OBJECTIVE_MET";

    private static final int MAX_STATEMENT = 2000;
    private static final int MAX_SCOPE_ITEMS = 40;
    private static final int MAX_MINUTES = 480;
    private static final int MAX_TURNS = 1000;
    private static final int MAX_DIRECTIVES_PER_MINUTE = 30;

    private final InteractionObjectiveRepository repository;
    private final PublicIdSequence publicIds;
    private final AuthorityService authority;
    private final DomainGuard domainGuard;
    private final OperatingConstitution operatingConstitution;
    private final AuditService audit;
    private final Clock clock;

    public ObjectiveService(InteractionObjectiveRepository repository, PublicIdSequence publicIds,
                            AuthorityService authority, DomainGuard domainGuard,
                            OperatingConstitution operatingConstitution, AuditService audit, Clock clock) {
        this.repository = repository;
        this.publicIds = publicIds;
        this.authority = authority;
        this.domainGuard = domainGuard;
        this.operatingConstitution = operatingConstitution;
        this.audit = audit;
        this.clock = clock;
    }

    /** Drafts a new objective, version 1, in DRAFT. */
    @Transactional
    public InteractionObjective draft(DraftObjectiveCommand command, CallerIdentity caller) {
        requireMayDraft(caller);
        var criteria = check(command, caller);
        var saved = repository.save(new InteractionObjective(publicIds.nextObjectivePublicId(), 1, command,
                criteria, caller.subject(), caller.function(), caller.actorType().name(), clock.instant()));
        recordDrafted(saved, caller);
        return saved;
    }

    /**
     * Drafts the next version of an objective (§6.3: changing an objective
     * needs a new version, approved by its owner). The domain does not change:
     * an objective for another domain is another objective.
     */
    @Transactional
    public InteractionObjective draftVersion(String reference, DraftObjectiveCommand command, CallerIdentity caller) {
        requireMayDraft(caller);
        var versions = repository.lockAllVersions(reference);
        if (versions.isEmpty()) {
            throw new ObjectiveNotFoundException(reference);
        }
        var first = versions.get(0);
        if (!first.getDomainCode().equals(command.domain())) {
            throw new RefusedException("OBJECTIVE_DOMAIN_FIXED", 422,
                    reference + " is an objective for '" + first.getDomainCode() + "'; a version cannot move it to '"
                            + command.domain() + "'.",
                    "Draft a new objective for the other domain, with carriesForward naming " + reference + " if it continues it.");
        }
        var criteria = check(command, caller);
        var next = versions.get(versions.size() - 1).getVersion() + 1;
        var saved = repository.save(new InteractionObjective(reference, next, command, criteria,
                caller.subject(), caller.function(), caller.actorType().name(), clock.instant()));
        recordDrafted(saved, caller);
        return saved;
    }

    /**
     * Approves a DRAFT version: a person with validate authority over the
     * domain says this is what sessions with experts in it are for.
     *
     * <p>The version in force, if any, is superseded in the same act, and older
     * drafts of the same objective are closed as overtaken: a decision on the
     * newer draft is a decision on them.
     */
    @Transactional
    public InteractionObjective approve(String reference, int version, String reason, CallerIdentity caller) {
        var versions = repository.lockAllVersions(reference);
        var candidate = versions.stream().filter(v -> v.getVersion() == version).findFirst()
                .orElseThrow(() -> new ObjectiveNotFoundException(reference, version));
        requirePersonWithAuthority(caller, candidate, ACTION_APPROVED);
        if (!caller.mayRead(candidate.getClassificationCeiling())) {
            deny(caller, ACTION_APPROVED, candidate, "ceiling above the approver's clearance");
            throw new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 403,
                    "The objective's ceiling is " + candidate.getClassificationCeiling() + " and you are cleared to "
                            + caller.clearance() + ": you cannot approve what you could not read in its sessions.",
                    "A person cleared to " + candidate.getClassificationCeiling() + " approves it, or a new version lowers the ceiling.");
        }
        if (candidate.getState() != ObjectiveState.DRAFT) {
            throw new RefusedException("OBJECTIVE_TRANSITION_REFUSED", 409,
                    reference + " v" + version + " is " + candidate.getState() + "; only a DRAFT is approved.",
                    "Draft a new version to change an objective that has been decided.");
        }
        requireReason(reason);
        domainGuard.requireGoverned(List.of(candidate.getDomainCode()));

        var now = clock.instant();
        var by = caller.subject();
        for (var other : versions) {
            if (other == candidate) {
                continue;
            }
            if (other.getState().inForce()) {
                other.supersede(version, by, now);
                audit.recordAllowed(caller, ACTION_SUPERSEDED, OBJECT_OBJECTIVE, other.getId(), reference,
                        (long) other.getVersion(), Map.of("supersededBy", version));
            } else if (other.getState() == ObjectiveState.DRAFT && other.getVersion() < version) {
                other.end(ObjectiveState.ABANDONED, by, "Overtaken by version " + version + ", which was approved.", now);
                audit.recordAllowed(caller, ACTION_ABANDONED, OBJECT_OBJECTIVE, other.getId(), reference,
                        (long) other.getVersion(), Map.of("reason", "overtaken by v" + version));
            }
        }
        // The superseded row must leave the in-force index before this one enters it.
        repository.flush();

        var eoc = operatingConstitution.current();
        candidate.approve(by, caller.function(), reason.trim(),
                eoc.map(OperatingConstitution.Snapshot::ref).orElse(null),
                eoc.map(OperatingConstitution.Snapshot::sha256).orElse(null), now);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason.trim());
        detail.put("domain", candidate.getDomainCode());
        detail.put("eoc", eoc.map(OperatingConstitution.Snapshot::ref).orElse("none adopted"));
        audit.recordAllowed(caller, ACTION_APPROVED, OBJECT_OBJECTIVE, candidate.getId(), reference,
                (long) version, detail);
        return candidate;
    }

    /** Ends a version that has not ended, with a reason: a person with authority over the domain decides. */
    @Transactional
    public InteractionObjective abandon(String reference, int version, String reason, CallerIdentity caller) {
        var candidate = require(reference, version);
        requirePersonWithAuthority(caller, candidate, ACTION_ABANDONED);
        requireReason(reason);
        candidate.end(ObjectiveState.ABANDONED, caller.subject(), reason.trim(), clock.instant());
        audit.recordAllowed(caller, ACTION_ABANDONED, OBJECT_OBJECTIVE, candidate.getId(), reference,
                (long) version, Map.of("reason", reason.trim()));
        return candidate;
    }

    /**
     * A directed session opens under this version (BAIP-001 §10.2). APPROVED
     * becomes ACTIVE; an ACTIVE version records one more session (several
     * experts, one objective, §10.3). Anything else is refused with the code
     * the session open returns: no objective in force, no session.
     */
    @Transactional
    public InteractionObjective activate(String reference, int version, String sessionPublicId, CallerIdentity caller) {
        var candidate = require(reference, version);
        if (!candidate.getState().inForce()) {
            throw new RefusedException("OBJECTIVE_NOT_APPROVED", 409,
                    reference + " v" + version + " is " + candidate.getState() + "; a session opens only under an "
                            + "objective a person approved and nobody has ended.",
                    "The objective's owner approves it in the console (What needs you, or Objectives).");
        }
        var was = candidate.getState();
        candidate.activate(sessionPublicId, clock.instant());
        audit.recordAllowed(caller, ACTION_ACTIVATED, OBJECT_OBJECTIVE, candidate.getId(), reference,
                (long) version, Map.of("session", String.valueOf(sessionPublicId), "was", was.name()));
        return candidate;
    }

    /**
     * Every exit criterion is decided MET against the map: the objective is
     * met. Refused while any criterion is UNMET, with the ones that are named.
     */
    @Transactional
    public InteractionObjective markMet(String reference, int version, Map<String, Object> map, CallerIdentity caller) {
        var candidate = require(reference, version);
        var verdicts = ExitCriteria.evaluate(candidate.getExitCriteria(), candidate.getFocusComponents(), map);
        var unmet = verdicts.stream().filter(v -> !v.met()).map(ExitCriteria.Verdict::code).toList();
        if (!unmet.isEmpty()) {
            throw new RefusedException("EXIT_CRITERIA_UNMET", 409,
                    reference + " v" + version + " is not met: " + String.join(", ", unmet) + " decided UNMET.",
                    "Continue the session toward the unmet criteria, or close it early with reasons.");
        }
        candidate.end(ObjectiveState.MET, caller.subject(), "Every exit criterion decided MET: "
                + String.join(", ", verdicts.stream().map(ExitCriteria.Verdict::code).toList()) + ".", clock.instant());
        audit.recordAllowed(caller, ACTION_MET, OBJECT_OBJECTIVE, candidate.getId(), reference, (long) version,
                Map.of("criteria", verdicts.size()));
        return candidate;
    }

    /** Decides the exit criteria against a map, changing nothing. */
    @Transactional(readOnly = true)
    public List<ExitCriteria.Verdict> evaluate(String reference, int version, Map<String, Object> map,
                                               CallerIdentity caller) {
        var candidate = readable(require(reference, version), caller);
        return ExitCriteria.evaluate(candidate.getExitCriteria(), candidate.getFocusComponents(), map);
    }

    /** One version, if this caller may see it. */
    @Transactional(readOnly = true)
    public InteractionObjective get(String reference, int version, CallerIdentity caller) {
        return readable(require(reference, version), caller);
    }

    /** Every version of one objective this caller may see, oldest first. */
    @Transactional(readOnly = true)
    public List<InteractionObjective> versions(String reference, CallerIdentity caller) {
        var all = repository.findByPublicIdOrderByVersionAsc(reference);
        if (all.isEmpty()) {
            throw new ObjectiveNotFoundException(reference);
        }
        var visible = all.stream().filter(v -> visible(v, caller)).toList();
        if (visible.isEmpty()) {
            throw new ObjectiveNotFoundException(reference);
        }
        return visible;
    }

    /**
     * Objectives this caller may see, newest first, optionally narrowed by
     * state and domain. A draft is shown only to a caller who takes part in
     * proposing or validating, and only within their clearance — what fails
     * either gate is left out, never refused, so the list never says that
     * something above the caller exists.
     */
    @Transactional(readOnly = true)
    public List<InteractionObjective> list(ObjectiveState state, String domain, CallerIdentity caller) {
        return repository.findAllByOrderByDraftedAtDesc().stream()
                .filter(o -> state == null || o.getState() == state)
                .filter(o -> domain == null || domain.isBlank() || o.getDomainCode().equalsIgnoreCase(domain.trim()))
                .filter(o -> visible(o, caller))
                .toList();
    }

    /** Drafts waiting for a person, oldest first: what "What needs you" lists. */
    @Transactional(readOnly = true)
    public List<InteractionObjective> waitingForApproval(CallerIdentity caller) {
        if (!caller.mayReadProposals()) {
            return List.of();
        }
        return repository.findByStateOrderByDraftedAtAsc(ObjectiveState.DRAFT).stream()
                .filter(o -> caller.mayRead(o.getClassificationCeiling()))
                .sorted(Comparator.comparing(InteractionObjective::getDraftedAt))
                .toList();
    }

    private InteractionObjective require(String reference, int version) {
        return repository.findByPublicIdAndVersion(reference, version)
                .orElseThrow(() -> new ObjectiveNotFoundException(reference, version));
    }

    private InteractionObjective readable(InteractionObjective objective, CallerIdentity caller) {
        if (!visible(objective, caller)) {
            throw new ObjectiveNotFoundException(objective.getPublicId(), objective.getVersion());
        }
        return objective;
    }

    private static boolean visible(InteractionObjective objective, CallerIdentity caller) {
        if (!caller.mayRead(objective.getClassificationCeiling())) {
            return false;
        }
        return objective.getState() != ObjectiveState.DRAFT || caller.mayReadProposals();
    }

    /** The draft's checks, in the order a drafter fixes them. Returns the resolved exit criteria. */
    private List<Map<String, Object>> check(DraftObjectiveCommand command, CallerIdentity caller) {
        if (command.movement() == null) {
            throw invalid("movement is required: EMPATHISE, IDENTIFY or REMOVE, the charter movement it serves (EOC-001 art. 1).");
        }
        if (command.kind() == null) {
            throw invalid("kind is required: DOMAIN_DECOMPOSITION, EXPERIENCE_DEEPENING, PAIN_DISCOVERY, GAP_CLOSURE or VALIDATION_WALKTHROUGH.");
        }
        if (command.statement() == null || command.statement().isBlank()) {
            throw invalid("statement is required: what the session is for, in a sentence a person and an expert can read.");
        }
        if (command.statement().length() > MAX_STATEMENT) {
            throw invalid("statement is at most " + MAX_STATEMENT + " characters.");
        }
        if (command.domain() == null || command.domain().isBlank()) {
            throw invalid("domain is required: the governed area whose authority approves the objective.");
        }
        if (command.inScope().isEmpty()) {
            throw invalid("scope.inScope needs at least one entry: the guard parks what is outside it, and with nothing "
                    + "inside it, everything is outside.");
        }
        if (command.inScope().size() > MAX_SCOPE_ITEMS || command.outOfScope().size() > MAX_SCOPE_ITEMS
                || command.focusComponents().size() > MAX_SCOPE_ITEMS) {
            throw invalid("Each scope list takes at most " + MAX_SCOPE_ITEMS + " entries.");
        }
        var overlap = command.inScope().stream().filter(command.outOfScope()::contains).toList();
        if (!overlap.isEmpty()) {
            throw invalid("Both in and out of scope: " + String.join(", ", overlap) + ".");
        }
        if (command.classificationCeiling() == null) {
            throw invalid("scope.classificationCeiling is required: nothing above it is grounded, voiced, quoted or proposed (EOC-001 art. 11).");
        }
        if (!caller.mayRead(command.classificationCeiling())) {
            throw new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 422,
                    "The ceiling " + command.classificationCeiling() + " is above this credential's clearance ("
                            + caller.clearance() + "); an objective's ceiling is no higher than its drafter's (BAIP-001 §14).",
                    "Lower the ceiling, or have someone cleared to it draft the objective.");
        }
        if (command.expertFunction() == null || !command.expertFunction().matches("[A-Z][A-Z0-9_]{1,63}")) {
            throw invalid("expert.function is required: the function the expert speaks for, e.g. MERCHANT_OPERATIONS.");
        }
        if (command.expertLanguage() == null || !command.expertLanguage().matches("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")) {
            throw invalid("expert.language is required, as a language tag, e.g. ar-IQ or en.");
        }
        if (command.budgetMaxMinutes() < 1 || command.budgetMaxMinutes() > MAX_MINUTES
                || command.budgetMaxTurns() < 1 || command.budgetMaxTurns() > MAX_TURNS
                || command.budgetMaxDirectivesPerMinute() < 1 || command.budgetMaxDirectivesPerMinute() > MAX_DIRECTIVES_PER_MINUTE) {
            throw invalid("budget: maxMinutes 1-" + MAX_MINUTES + ", maxTurns 1-" + MAX_TURNS
                    + ", maxDirectivesPerMinute 1-" + MAX_DIRECTIVES_PER_MINUTE + ".");
        }
        if (command.carriesForward() != null) {
            if (!command.carriesForward().matches("OBJ-[0-9]{8}")) {
                throw invalid("carriesForward names an objective, OBJ-########.");
            }
            if (!repository.existsByPublicId(command.carriesForward())) {
                throw new ObjectiveNotFoundException(command.carriesForward());
            }
        }
        domainGuard.requireGoverned(List.of(command.domain()));
        return ExitCriteria.resolve(command.exitCriteria());
    }

    private void requireMayDraft(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_DRAFTED, OBJECT_OBJECTIVE, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Drafting an objective takes the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
    }

    /**
     * D-3: a person approves every objective. An agent never does, whatever
     * the configured agent write mode, and a person needs validate authority
     * over the objective's domain.
     */
    private void requirePersonWithAuthority(CallerIdentity caller, InteractionObjective objective, String action) {
        if (caller.actorType() != ActorType.HUMAN) {
            deny(caller, action, objective, "not a person");
            throw new RefusedException("APPROVAL_BY_A_PERSON", 403,
                    "An agent drafts an objective; only a person approves or abandons one (BAIP-001 §6.3, EOC-001 art. 8).",
                    "A person with authority over '" + objective.getDomainCode() + "' decides it in the console.");
        }
        if (!authority.canValidate(caller, List.of(objective.getDomainCode()))) {
            deny(caller, action, objective, "no validate authority over the domain");
            throw new NotAuthorizedException("Function %s holds no validation authority over '%s'; the objective's owner is a person who does."
                    .formatted(caller.function(), objective.getDomainCode()));
        }
    }

    private void deny(CallerIdentity caller, String action, InteractionObjective objective, String reason) {
        audit.recordDenied(caller, action, OBJECT_OBJECTIVE, objective.getId(), objective.getPublicId(),
                (long) objective.getVersion(), Map.of("reason", reason, "function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name(), "domain", objective.getDomainCode()));
    }

    private void recordDrafted(InteractionObjective saved, CallerIdentity caller) {
        audit.recordAllowed(caller, ACTION_DRAFTED, OBJECT_OBJECTIVE, saved.getId(), saved.getPublicId(),
                (long) saved.getVersion(), Map.of("domain", saved.getDomainCode(), "kind", saved.getKind().name(),
                        "criteria", saved.getExitCriteria().size()));
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw invalid("A reason is required: it goes on the record beside your name and function.");
        }
    }

    private static RefusedException invalid(String reason) {
        return new RefusedException("OBJECTIVE_INVALID", 422, reason,
                "Correct the draft and send it again; GET /api/v1/objectives/exit-rules lists the exit-criterion rules.");
    }
}
