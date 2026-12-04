package com.isc.edrak.manufacturing;

import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.enrichment.EnrichmentKind;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.experience.ProposeExperienceCommand;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeType;
import com.isc.edrak.knowledge.ProposeKnowledgeCommand;
import com.isc.edrak.outcome.OutcomeDefinitionService;
import com.isc.edrak.outcome.OutcomeDirection;
import com.isc.edrak.outcome.ProposeOutcomeCommand;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.SuggestionOutcome;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The expert's ruling on a draft, on the console (ADR-093).
 *
 * <p>For each task the engine puts in front of an area's expert — a facet, the outcome metric, the principles — the
 * expert reads Helix's draft with where it is seen, and accepts it, corrects it and accepts it, writes their own, or
 * rejects it with a reason. What they accept is filed as their own act, in the ordinary governed record:
 * <ul>
 *   <li>a facet: knowledge tagged {@code facet:<code>} and {@code experience:EXP-…}, citing the suggestion
 *       ({@code inspiredBy:SUG-…});</li>
 *   <li>the outcome metric: an outcome definition for the area;</li>
 *   <li>the principles: a new version of the experience naming them, chosen from ISC's confirmed principles.</li>
 * </ul>
 * Proposed in the expert's name; and, when the expert may validate in the area, confirmed by them in the same act —
 * both recorded, and audited as one ruling. An expert who may not validate there leaves it proposed for a person who
 * can. How money moves, trust and disputes are never filed here: they are a transaction pattern's (ADR-087).
 *
 * <p>This amends the owner's rule of 18 October 2026 (a Helix suggestion becomes part of the record only through an
 * agent's proposal citing it, with the person's words verbatim): a named area expert accepting a draft on the console
 * is the expert's own act, with the suggestion kept as what inspired it. The suggestion's outcome says so —
 * AFFIRMED, keyed to the person, never their words — and Helix hears only that.
 */
@Service
public class ExpertReview {

    public static final String ACTION_ACCEPTED = "MANUFACTURING_DRAFT_ACCEPTED";
    public static final String ACTION_REJECTED = "MANUFACTURING_DRAFT_REJECTED";
    /** The concept code that cites the suggestion a filing was inspired by. */
    public static final String INSPIRED_BY_PREFIX = "inspiredBy:";

    /**
     * What the expert sends. A field left out takes the draft's own; with no suggestion, the expert's own words are
     * required.
     */
    public record Ruling(String suggestion, String title, String content, String name, String description, String unit,
                         String direction, Double target, List<String> principleCodes, String reason,
                         Boolean acknowledgeUnresolved) {

        /** A ruling that does not acknowledge an unresolved consistency check: every ruling before ruling A6. */
        public Ruling(String suggestion, String title, String content, String name, String description, String unit,
                      String direction, Double target, List<String> principleCodes, String reason) {
            this(suggestion, title, content, name, description, unit, direction, target, principleCodes, reason, null);
        }
    }

    /**
     * What the ruling filed: the record's id and version, and whether the expert confirmed it in the same act.
     * {@code consistency}: what the check of ruling A6 found for the words filed (CLEAR, CONFLICT_CORRECTED,
     * UNRESOLVED_ACKNOWLEDGED), null when nothing external was filed.
     */
    public record Ruled(String task, String decision, String filedRef, Long filedVersion, boolean confirmed,
                        String suggestion, String next, String consistency) {

        Ruled(String task, String decision, String filedRef, Long filedVersion, boolean confirmed, String suggestion,
              String next) {
            this(task, decision, filedRef, filedVersion, confirmed, suggestion, next, null);
        }

        Ruled withConsistency(String outcome) {
            return new Ruled(task, decision, filedRef, filedVersion, confirmed, suggestion, next, outcome);
        }
    }

    /** What the check of ruling A6 found for the words a ruling would file, and the outcome a ruling records. */
    record Checked(ConsistencyCheck.ConsistencyResult result, String recorded) {
    }

    private final ManufacturingTasks tasks;
    private final AreaExperts experts;
    private final AuthorityService authority;
    private final KnowledgeLifecycleService knowledge;
    private final OutcomeDefinitionService outcomes;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final ConstitutionService constitution;
    private final ObjectProvider<HelixSuggestionRegister> suggestions;
    private final AuditService audit;
    private final Clock clock;
    private ConsistencyCheck consistency;

    /** Ruling A6: optional, so a context without it still rules (its rulings are then unchecked and say so). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setConsistencyCheck(ConsistencyCheck consistency) {
        this.consistency = consistency;
    }

    public ExpertReview(ManufacturingTasks tasks, AreaExperts experts, AuthorityService authority,
                        KnowledgeLifecycleService knowledge, OutcomeDefinitionService outcomes,
                        ExperienceLifecycleService experiences, ExperienceVersionRepository versions,
                        ConstitutionService constitution, ObjectProvider<HelixSuggestionRegister> suggestions,
                        AuditService audit, Clock clock) {
        this.tasks = tasks;
        this.experts = experts;
        this.authority = authority;
        this.knowledge = knowledge;
        this.outcomes = outcomes;
        this.experiences = experiences;
        this.versions = versions;
        this.constitution = constitution;
        this.suggestions = suggestions;
        this.audit = audit;
        this.clock = clock;
    }

    /** Whether this caller rules on the task: a person named expert for its area, or one who may validate there. */
    public boolean mayRule(CallerIdentity caller, ManufacturingTasks.Task task) {
        if (caller == null || caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_PROPOSE)
                || !caller.mayRead(com.isc.edrak.common.Classification.valueOf(task.classification()))) {
            return false;
        }
        return experts.isExpert(caller.subject(), task.domainCodes()) || mayConfirm(caller, task);
    }

    /** Whether the caller's ruling confirms in the same act: they may validate in the task's areas. */
    boolean mayConfirm(CallerIdentity caller, ManufacturingTasks.Task task) {
        return caller.hasScope(CallerIdentity.SCOPE_VALIDATE) && !task.domainCodes().isEmpty()
                && authority.canValidate(caller, task.domainCodes());
    }

    @Transactional
    public Ruled accept(String taskRef, Ruling ruling, CallerIdentity caller) {
        var task = require(taskRef, caller, ACTION_ACCEPTED);
        var r = ruling == null ? new Ruling(null, null, null, null, null, null, null, null, null, null) : ruling;
        var draft = r.suggestion() == null || r.suggestion().isBlank() ? null : draftOf(task, r.suggestion(), caller);
        var version = versions.findByExperienceIdAndState(experiences.require(task.experienceRef()).getId(),
                LifecycleState.CONFIRMED).orElseThrow(() -> new RefusedException("EXPERIENCE_NOT_CONFIRMED", 409,
                task.experienceRef() + " has no confirmed version to manufacture.", "Confirm it first.", null));
        var reason = nb(r.reason()) ? r.reason().strip() : draft == null
                ? "Written by the area's expert on the Manufacturing desk (ADR-093)."
                : "Accepted as the area's expert from " + draft.ref() + " on the Manufacturing desk (ADR-093).";
        var confirm = mayConfirm(caller, task);
        // Ruling A6: a Helix draft is checked against the experience's confirmed record before it is filed.
        var checked = draft == null ? null : checked(task, draft, r);
        Ruled ruled = switch (task.kind()) {
            case Blockers.FACET -> facet(task, version, draft, r, reason, confirm, caller);
            case Blockers.OUTCOME_METRIC -> metric(task, version, draft, r, reason, confirm, caller);
            case Blockers.PRINCIPLES -> principles(task, version, draft, r, reason, confirm, caller);
            case Blockers.PRINCIPLE_EVIDENCE, Blockers.VISION_EVIDENCE -> evidence(task, version, draft, r, reason, confirm,
                    caller);
            default -> throw new RefusedException("NOT_AN_EXPERT_TASK", 422, task.publicId() + " waits on "
                    + task.blocker() + ", which is not drafted for an expert.",
                    "Act on it where the desk says: its next action.", null);
        };
        var detail = new LinkedHashMap<String, Object>();
        detail.put("task", task.publicId());
        detail.put("experience", task.experienceRef());
        detail.put("blocker", task.blocker());
        detail.put("decision", ruled.decision());
        detail.put("filed", ruled.filedRef() + (ruled.filedVersion() == null ? "" : " v" + ruled.filedVersion()));
        detail.put("confirmed", ruled.confirmed());
        if (draft != null) {
            detail.put("suggestion", draft.ref());
        }
        audit.recordAllowed(caller, ACTION_ACCEPTED, ManufacturingEngine.OBJECT, task.id(), task.publicId(), null,
                detail);
        if (checked != null) {
            ruled = ruled.withConsistency(checked.recorded());
            detail.put("consistency", checked.recorded());
        }
        tasks.ruled(task, draft == null ? null : draft.ref(), ruled.decision(), reason, ruled.filedRef(),
                ruled.filedVersion(), ruled.confirmed(), caller.subject(), clock.instant(),
                checked == null ? null : checked.recorded(), checked == null ? null : checked.result().asDetail());
        return ruled;
    }

    /**
     * What the check of ruling A6 finds for the words this ruling would file, without filing anything: the desk shows
     * it before the expert presses Accept.
     */
    @Transactional(readOnly = true)
    public ConsistencyCheck.ConsistencyResult check(String taskRef, Ruling ruling, CallerIdentity caller) {
        var task = require(taskRef, caller, ACTION_ACCEPTED);
        var r = ruling == null ? new Ruling(null, null, null, null, null, null, null, null, null, null) : ruling;
        if (r.suggestion() == null || r.suggestion().isBlank() || consistency == null || !CHECKED_KINDS.contains(task.kind())) {
            return null;
        }
        var draft = draftOf(task, r.suggestion(), caller);
        return consistency.check(task.experienceRef(), wordsOf(task, draft, r), null);
    }

    /** The kinds whose drafts are statements a record can contradict; principles are codes, chosen from a list. */
    static final java.util.Set<String> CHECKED_KINDS = java.util.Set.of(Blockers.FACET, Blockers.OUTCOME_METRIC,
            Blockers.PRINCIPLE_EVIDENCE, Blockers.VISION_EVIDENCE);

    /**
     * Ruling A6, before filing: CLEAR goes on; CONFLICT is refused with both statements (correct the words, reject the
     * draft, or change the confirmed record through its own act); UNRESOLVED is refused unless the expert says so in
     * the ruling with a reason. Corrected words that clear a conflicting draft are recorded as such.
     */
    private Checked checked(ManufacturingTasks.Task task, HelixSuggestionView draft, Ruling r) {
        if (consistency == null || !CHECKED_KINDS.contains(task.kind())) {
            return null;
        }
        var words = wordsOf(task, draft, r);
        var result = consistency.check(task.experienceRef(), words, null);
        if (ConsistencyCheck.CONFLICT.equals(result.outcome())) {
            var lines = result.conflicts().stream().map(c -> c.ref() + " (" + c.kind() + ") says \u201c" + c.record()
                    + "\u201d; the words say \u201c" + c.draft() + "\u201d").toList();
            throw new RefusedException("DRAFT_CONFLICTS_WITH_THE_RECORD", 409, "These words contradict what is "
                    + "confirmed: " + String.join("; ", lines) + ".", "Correct the words, reject the draft, or change "
                    + "the confirmed record through its own act first. Accepting never overrides confirmed truth "
                    + "(ruling A6).", "content");
        }
        if (ConsistencyCheck.UNRESOLVED.equals(result.outcome())) {
            if (!Boolean.TRUE.equals(r.acknowledgeUnresolved()) || !nb(r.reason())) {
                throw new RefusedException("CONSISTENCY_UNRESOLVED", 409, "Whether these words agree with what is "
                        + "confirmed could not be settled: " + result.reason() + ".", "Correct the words, or submit "
                        + "with acknowledgeUnresolved and a reason saying what is uncertain; it is recorded with the "
                        + "ruling (ruling A6).", "acknowledgeUnresolved");
            }
            return new Checked(result, "UNRESOLVED_ACKNOWLEDGED");
        }
        var own = draftWordsOf(task, draft);
        if (!own.equals(words) && ConsistencyCheck.CONFLICT.equals(
                consistency.check(task.experienceRef(), own, null).outcome())) {
            return new Checked(result, "CONFLICT_CORRECTED");
        }
        return new Checked(result, ConsistencyCheck.CLEAR);
    }

    /** The words a ruling would file: the expert's where given, else the draft's own (as facet() and metric() do). */
    private static String wordsOf(ManufacturingTasks.Task task, HelixSuggestionView draft, Ruling r) {
        if (Blockers.OUTCOME_METRIC.equals(task.kind())) {
            var name = nb(r.name()) ? r.name().strip() : clip(draft.text(), 200);
            var description = nb(r.description()) ? r.description().strip() : text(draft.detail().get("content"), name);
            return name + "\n\n" + description;
        }
        var title = nb(r.title()) ? r.title().strip() : clip(draft.text(), 200);
        var content = nb(r.content()) ? r.content().strip() : text(draft.detail().get("content"), draft.text());
        return title + "\n\n" + content;
    }

    private static String draftWordsOf(ManufacturingTasks.Task task, HelixSuggestionView draft) {
        return wordsOf(task, draft, new Ruling(null, null, null, null, null, null, null, null, null, null));
    }

    @Transactional
    public Ruled reject(String taskRef, String suggestionRef, String reason, CallerIdentity caller) {
        var task = require(taskRef, caller, ACTION_REJECTED);
        if (suggestionRef == null || suggestionRef.isBlank()) {
            throw new RefusedException("SUGGESTION_REQUIRED", 422, "Name the draft you reject.", "Send suggestion.",
                    "suggestion");
        }
        if (reason == null || reason.isBlank()) {
            throw new RefusedException("REJECT_REASON_REQUIRED", 422, "Say why the draft is wrong; the reason stays "
                    + "on the record and Helix is not sent it.", "Send reason.", "reason");
        }
        var draft = draftOf(task, suggestionRef.strip(), caller);
        var register = suggestions.getIfAvailable();
        if (register != null) {
            register.record(new HelixSuggestionRegister.RecordOutcome(draft.ref(), SuggestionOutcome.DECLINED, null,
                    null, null, personKey(caller)), caller);
        }
        tasks.ruled(task, draft.ref(), "REJECTED", reason.strip(), null, null, false, caller.subject(),
                clock.instant());
        audit.recordAllowed(caller, ACTION_REJECTED, ManufacturingEngine.OBJECT, task.id(), task.publicId(), null,
                Map.of("task", task.publicId(), "experience", task.experienceRef(), "blocker", task.blocker(),
                        "suggestion", draft.ref(), "reason", reason.strip()));
        return new Ruled(task.publicId(), "REJECTED", null, null, false, draft.ref(),
                "The draft is put aside for this task. Accept another, or write the facet in your own words.");
    }

    // ── what each ruling files ────────────────────────────────────────────────

    private Ruled facet(ManufacturingTasks.Task task, ExperienceVersion version, HelixSuggestionView draft, Ruling r,
                        String reason, boolean confirm, CallerIdentity caller) {
        var code = task.subject();
        var facet = ExperienceFacets.byCode(code);
        if (facet == null || facet.structural() || ExperienceFacets.PATTERN_ONLY.contains(code)) {
            throw new RefusedException("FACET_NOT_FILED_HERE", 422, "The facet " + code + " is not covered by an "
                    + "expert's statement: " + (ExperienceFacets.PATTERN_ONLY.contains(code)
                    ? "how money moves, trust and disputes are the transaction pattern's to say (ADR-087)."
                    : "it is read from the record's own fields."), "Act on it where the desk says.", null);
        }
        var draftTitle = draft == null ? null : clip(draft.text(), 200);
        var draftContent = draft == null ? null : text(draft.detail().get("content"), draft.text());
        var title = nb(r.title()) ? r.title().strip() : draftTitle;
        var content = nb(r.content()) ? r.content().strip() : draftContent;
        if (!nb(title) || !nb(content)) {
            throw new RefusedException("EXPERT_WORDS_REQUIRED", 422, "Say the facet in your own words: a title and "
                    + "what it says.", "Send title and content, or accept a draft.", "content");
        }
        var decision = draft == null ? "OWN_WORDS"
                : title.equals(draftTitle) && content.equals(draftContent) ? "ACCEPTED" : "EDITED";
        var concepts = new ArrayList<String>(List.of(ExperienceFacets.tag(code),
                ExperienceFacets.EXPERIENCE_TAG_PREFIX + task.experienceRef()));
        if (draft != null) {
            concepts.add(INSPIRED_BY_PREFIX + draft.ref());
        }
        var proposed = knowledge.propose(new ProposeKnowledgeCommand(KnowledgeType.SEMANTIC, title, content, null,
                List.copyOf(version.getDomainCodes()), List.copyOf(concepts), version.getClassification(), null, null,
                null, version.getOwnerFunction(), List.of()), caller);
        var ref = proposed.getEntry().getPublicId();
        var confirmed = false;
        if (confirm) {
            knowledge.confirmFiled(ref, proposed.getVersion(), reason, caller);
            confirmed = true;
        }
        affirm(draft, ref, caller);
        return new Ruled(task.publicId(), decision, ref, proposed.getVersion(), confirmed,
                draft == null ? null : draft.ref(), confirmed ? "Filed and confirmed: the facet is covered."
                : "Filed as a proposal: a person with authority over the area confirms it under What needs you.");
    }

    /**
     * Ruling A5: the evidence that the version answers a principle, or addresses a vision statement, in the expert's
     * words (or a draft's, corrected). Filed as knowledge carrying the requirement's tag, every facet the statement
     * expects, the experience and this version; confirmed in the same act only by a person who may validate there.
     */
    private Ruled evidence(ManufacturingTasks.Task task, ExperienceVersion version, HelixSuggestionView draft, Ruling r,
                           String reason, boolean confirm, CallerIdentity caller) {
        var requirement = task.suggested() == null ? Map.<String, Object>of() : task.suggested();
        var tag = requirement.get("tag") == null ? null : String.valueOf(requirement.get("tag"));
        if (tag == null || tag.isBlank()) {
            throw new RefusedException("REQUIREMENT_UNKNOWN", 409, task.publicId() + " does not say what it needs evidence "
                    + "for.", "Walk the experience again from the desk.", null);
        }
        var draftTitle = draft == null ? null : clip(draft.text(), 200);
        var draftContent = draft == null ? null : text(draft.detail().get("content"), draft.text());
        var title = nb(r.title()) ? r.title().strip() : draftTitle;
        var content = nb(r.content()) ? r.content().strip() : draftContent;
        if (!nb(title) || !nb(content)) {
            throw new RefusedException("EXPERT_WORDS_REQUIRED", 422, "Say how the experience answers it, in your own "
                    + "words: a title and what it shows.", "Send title and content.", "content");
        }
        var concepts = new ArrayList<String>(List.of(tag, ExperienceFacets.EXPERIENCE_TAG_PREFIX + task.experienceRef(),
                com.isc.edrak.aspectauthority.gate.ConstitutionalEvidence.versionTag(task.experienceRef(),
                        version.getVersion())));
        if (requirement.get("expects") instanceof List<?> expects) {
            expects.forEach(f -> concepts.add(ExperienceFacets.tag(String.valueOf(f))));
        }
        if (draft != null) {
            concepts.add(INSPIRED_BY_PREFIX + draft.ref());
        }
        var decision = draft == null ? "OWN_WORDS"
                : title.equals(draftTitle) && content.equals(draftContent) ? "ACCEPTED" : "EDITED";
        var proposed = knowledge.propose(new ProposeKnowledgeCommand(KnowledgeType.SEMANTIC, title, content, null,
                List.copyOf(version.getDomainCodes()), List.copyOf(concepts), version.getClassification(), null, null,
                null, version.getOwnerFunction(), List.of()), caller);
        var ref = proposed.getEntry().getPublicId();
        var confirmed = false;
        if (confirm) {
            knowledge.confirmFiled(ref, proposed.getVersion(), reason, caller);
            confirmed = true;
        }
        affirm(draft, ref, caller);
        return new Ruled(task.publicId(), decision, ref, proposed.getVersion(), confirmed,
                draft == null ? null : draft.ref(), confirmed ? "Filed and confirmed for v" + version.getVersion()
                + ": the gate counts it once it re-runs."
                : "Filed as a proposal: a person with authority over the area confirms it under What needs you.");
    }

    private Ruled metric(ManufacturingTasks.Task task, ExperienceVersion version, HelixSuggestionView draft, Ruling r,
                         String reason, boolean confirm, CallerIdentity caller) {
        var d = draft == null ? Map.<String, Object>of() : draft.detail();
        var name = nb(r.name()) ? r.name().strip() : draft == null ? null : clip(draft.text(), 200);
        var description = nb(r.description()) ? r.description().strip() : text(d.get("content"), name);
        var unit = nb(r.unit()) ? r.unit().strip() : text(d.get("unit"), null);
        var direction = nb(r.direction()) ? r.direction().strip().toUpperCase(Locale.ROOT) : text(d.get("direction"), null);
        var target = r.target() != null ? r.target() : d.get("target") instanceof Number n ? n.doubleValue() : null;
        if (!nb(name) || !nb(unit) || !nb(direction)) {
            throw new RefusedException("METRIC_INCOMPLETE", 422, "A metric needs its name, its unit and whether higher "
                    + "or lower is better.", "Send name, unit and direction (HIGHER_IS_BETTER or LOWER_IS_BETTER).",
                    "unit");
        }
        OutcomeDirection dir;
        try {
            dir = OutcomeDirection.valueOf(direction);
        } catch (IllegalArgumentException unknown) {
            throw new RefusedException("METRIC_DIRECTION", 422, direction + " is not a direction ISC knows.",
                    "HIGHER_IS_BETTER or LOWER_IS_BETTER.", "direction");
        }
        var area = version.getDomainCodes().isEmpty() ? "experience" : version.getDomainCodes().getFirst();
        var code = slug(area + "-" + name);
        var edited = draft != null && !(name.equals(clip(draft.text(), 200)) && unit.equals(text(d.get("unit"), null))
                && direction.equals(text(d.get("direction"), null)) && !nb(r.description()) && r.target() == null);
        var decision = draft == null ? "OWN_WORDS" : edited ? "EDITED" : "ACCEPTED";
        var proposed = outcomes.propose(new ProposeOutcomeCommand(code, name, description, unit, dir,
                dir == OutcomeDirection.INFORMATIONAL || target == null ? null : BigDecimal.valueOf(target),
                List.copyOf(version.getDomainCodes()), version.getClassification(), version.getOwnerFunction(), null),
                caller);
        var ref = proposed.getOutcome().getPublicId();
        var confirmed = false;
        if (confirm) {
            outcomes.confirm(ref, proposed.getVersion(), reason, caller);
            confirmed = true;
        }
        // An outcome definition is not a result a suggestion's outcome can name (V105): the ruling keeps the link.
        return new Ruled(task.publicId(), decision, ref, proposed.getVersion(), confirmed,
                draft == null ? null : draft.ref(), confirmed ? "Filed and confirmed: the outcome can be measured."
                : "Filed as a proposal: a person with authority over the area confirms it under What needs you.");
    }

    @SuppressWarnings("unchecked")
    private Ruled principles(ManufacturingTasks.Task task, ExperienceVersion version, HelixSuggestionView draft,
                             Ruling r, String reason, boolean confirm, CallerIdentity caller) {
        var chosen = new LinkedHashSet<String>();
        if (r.principleCodes() != null && !r.principleCodes().isEmpty()) {
            r.principleCodes().stream().filter(ExpertReview::nb).map(String::strip).forEach(chosen::add);
        } else if (draft != null && draft.detail().get("principleCodes") instanceof List<?> codes) {
            codes.forEach(c -> chosen.add(String.valueOf(c)));
        }
        var confirmedCodes = constitution.confirmedPrinciples().stream().map(p -> p.getPrinciple().getCode()).toList();
        var unknown = chosen.stream().filter(c -> !confirmedCodes.contains(c)).toList();
        if (chosen.isEmpty() || !unknown.isEmpty()) {
            throw new RefusedException("PRINCIPLES_UNKNOWN", 422, chosen.isEmpty() ? "Choose the principles it "
                    + "answers to." : "Not among ISC's confirmed principles: " + String.join(", ", unknown) + ".",
                    "Choose from the confirmed principles the desk lists.", "principleCodes");
        }
        var drafted = draft != null && draft.detail().get("principleCodes") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.<String>of();
        var decision = draft == null ? "OWN_WORDS" : drafted.equals(List.copyOf(chosen)) ? "ACCEPTED" : "EDITED";
        var e = version.getExperience();
        var command = new ProposeExperienceCommand(e.getCode(), version.getName(), version.getIntent(),
                version.getTrigger(), version.getPreconditions(), version.getPersonaCodes(),
                version.getDesiredHumanOutcome(), version.getDesiredBusinessOutcome(), List.copyOf(chosen),
                version.getInteractionBudget(), version.getCapabilityRefs(), version.getPatternCodes(),
                version.getKnowledgeRefs(), version.getDomainCodes(), version.getClassification(),
                version.getEffectiveFrom(), version.getEffectiveTo(), version.getOwnerFunction());
        var proposed = experiences.proposeNewVersion(e.getPublicId(), command, version.getRecordRefs(), caller);
        var confirmed = false;
        if (confirm) {
            experiences.confirmFiled(e.getPublicId(), proposed.getVersion(), reason, caller);
            confirmed = true;
        }
        affirm(draft, e.getPublicId(), caller);
        return new Ruled(task.publicId(), decision, e.getPublicId(), proposed.getVersion(), confirmed,
                draft == null ? null : draft.ref(), confirmed
                ? "v" + proposed.getVersion() + " names them and is confirmed; the critic reads them next."
                : "v" + proposed.getVersion() + " is proposed: a person with authority over the area confirms it.");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private ManufacturingTasks.Task require(String taskRef, CallerIdentity caller, String action) {
        var task = tasks.find(taskRef == null ? "" : taskRef.strip())
                .filter(t -> caller.mayRead(com.isc.edrak.common.Classification.valueOf(t.classification())))
                .orElseThrow(() -> new RefusedException("TASK_NOT_FOUND", 404, "No manufacturing task " + taskRef + ".",
                        "Read the Manufacturing desk.", null));
        if (!task.live()) {
            throw new RefusedException("TASK_DONE", 409, task.publicId() + " is done: " + task.doneBecause() + ".",
                    "Nothing is owed on it.", null);
        }
        if (!mayRule(caller, task)) {
            audit.recordDenied(caller, action, ManufacturingEngine.OBJECT, task.id(), task.publicId(), null,
                    Map.of("task", task.publicId(), "areas", task.domainCodes()));
            throw new NotAuthorizedException(("Ruling on %s is for the expert named for %s, or a person who may "
                    + "validate there; an agent never rules.").formatted(task.publicId(),
                    String.join(", ", task.domainCodes())));
        }
        return task;
    }

    /** A suggestion the task holds as a draft (or that serves its facet); refused otherwise. */
    private HelixSuggestionView draftOf(ManufacturingTasks.Task task, String ref, CallerIdentity caller) {
        var register = suggestions.getIfAvailable();
        if (register == null) {
            throw new RefusedException("SUGGESTIONS_UNAVAILABLE", 503, "Helix's suggestions are not available here.",
                    "Write the facet in your own words.", null);
        }
        var view = register.require(ref, caller);
        var serves = task.draftRefs().contains(view.ref());
        if (!serves) {
            var code = FacetFit.facetOf(view);
            var wanted = switch (task.kind()) {
                case Blockers.OUTCOME_METRIC -> EnrichmentKind.DRAFT_OUTCOME_METRIC;
                case Blockers.PRINCIPLES -> EnrichmentKind.DRAFT_PRINCIPLES;
                default -> task.subject();
            };
            serves = wanted != null && wanted.equals(code);
        }
        if (!serves) {
            throw new RefusedException("NOT_A_DRAFT_OF_THE_TASK", 422, view.ref() + " is not a draft of "
                    + task.blocker() + ".", "Accept one of the drafts the task lists.", "suggestion");
        }
        return view;
    }

    /** The suggestion's outcome: AFFIRMED by this person, naming what was filed; nothing when there was none. */
    private void affirm(HelixSuggestionView draft, String resultingRef, CallerIdentity caller) {
        var register = suggestions.getIfAvailable();
        if (draft == null || register == null) {
            return;
        }
        register.record(new HelixSuggestionRegister.RecordOutcome(draft.ref(), SuggestionOutcome.AFFIRMED, null, null,
                resultingRef, personKey(caller)), caller);
    }

    private static String personKey(CallerIdentity caller) {
        return "person:" + caller.subject();
    }

    static String slug(String s) {
        var out = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (out.isEmpty()) {
            out = "outcome";
        }
        return out.length() > 60 ? out.substring(0, 60).replaceAll("-$", "") : out;
    }

    private static String text(Object value, String otherwise) {
        return value == null || String.valueOf(value).isBlank() ? otherwise : String.valueOf(value).strip();
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return null;
        }
        var t = s.strip();
        return t.codePointCount(0, t.length()) <= max ? t : t.substring(0, t.offsetByCodePoints(0, max));
    }

    private static boolean nb(String s) {
        return s != null && !s.isBlank();
    }
}
