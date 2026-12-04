package com.isc.edrak.manufacturing;

import com.isc.edrak.common.Classification;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The Manufacturing desk (ADR-093): per confirmed experience, what it waits on, whom, since when, the drafts in front
 * of them and the next action — read from the engine's tasks. Nothing here acts; the desk's buttons go to the
 * ordinary acts (the expert's ruling, confirming a journey or a decision, owning a gap).
 */
@Service
public class ManufacturingDesk {

    /** The blockers an area's expert rules on, with a draft (the rest are confirmed or owned where they stand). */
    public static final java.util.Set<String> EXPERT_KINDS = ManufacturingEngine.EXPERT_KINDS;

    /** One task as the desk shows it. */
    public record TaskView(String publicId, String experienceRef, long experienceVersion, String blocker, String kind,
                           String subject, String detail, String state, String assigneeKind, List<String> assignees,
                           boolean mine, List<String> draftRefs, Map<String, Object> suggested, String since,
                           long daysWaiting, int nudges, String lastNudgedAt, String next, String action) {
    }

    /** One experience on the desk. */
    public record ExperienceRow(String experienceRef, String name, long version, List<String> areaCodes,
                                List<AreaExperts.AreaExpert> experts, List<TaskView> tasks, int mine) {
    }

    public record Desk(List<ExperienceRow> experiences, int tasks, int mine, boolean engineOn, String asOf) {
    }

    /** A draft in front of the expert: Helix's suggestion as it stands, with where it is seen. */
    public record DraftView(String ref, String kind, String text, String language, Map<String, Object> detail,
                        List<String> seenIn, String enrichmentRef, String createdAt, int affirmedBy, int declinedBy) {
    }

    /** One task whole: its drafts, the rulings on it, and what may be chosen for it. */
    public record TaskDetail(TaskView task, String experienceName, List<DraftView> drafts,
                             List<Map<String, Object>> rulings, List<Map<String, String>> principleChoices,
                             boolean mayRule, boolean confirmsInTheSameAct, String question) {
    }

    private final ManufacturingTasks tasks;
    private final AreaExperts experts;
    private final ExpertReview review;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository versions;
    private final ConstitutionService constitution;
    private final ObjectProvider<HelixSuggestionRegister> suggestions;
    private final ManufacturingProperties properties;
    private final Clock clock;

    public ManufacturingDesk(ManufacturingTasks tasks, AreaExperts experts, ExpertReview review,
                             ExperienceRepository experiences, ExperienceVersionRepository versions,
                             ConstitutionService constitution, ObjectProvider<HelixSuggestionRegister> suggestions,
                             ManufacturingProperties properties, Clock clock) {
        this.tasks = tasks;
        this.experts = experts;
        this.review = review;
        this.experiences = experiences;
        this.versions = versions;
        this.constitution = constitution;
        this.suggestions = suggestions;
        this.properties = properties;
        this.clock = clock;
    }

    /** Whether the task waits on this caller: named, or of a function named, or the expert of its area. */
    public static boolean mine(ManufacturingTasks.Task t, CallerIdentity caller) {
        if (caller == null || caller.isAgent()) {
            return false;
        }
        if (t.assignees().contains("person:" + caller.subject())) {
            return true;
        }
        return caller.function() != null && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                && t.assignees().contains("function:" + caller.function().toUpperCase(java.util.Locale.ROOT));
    }

    @Transactional(readOnly = true)
    public Desk desk(CallerIdentity caller, boolean onlyMine) {
        var byExperience = new LinkedHashMap<String, List<TaskView>>();
        var total = 0;
        var mineCount = 0;
        for (var t : tasks.live()) {
            if (!caller.mayRead(Classification.valueOf(t.classification()))) {
                continue;
            }
            var view = view(t, caller);
            if (onlyMine && !view.mine()) {
                continue;
            }
            byExperience.computeIfAbsent(t.experienceRef(), k -> new ArrayList<>()).add(view);
            total++;
            mineCount += view.mine() ? 1 : 0;
        }
        var rows = new ArrayList<ExperienceRow>();
        for (var e : byExperience.entrySet()) {
            var experience = experiences.findByPublicId(e.getKey()).orElse(null);
            var version = experience == null ? null
                    : versions.findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED).orElse(null);
            var areas = version == null ? List.<String>of() : List.copyOf(version.getDomainCodes());
            rows.add(new ExperienceRow(e.getKey(), version == null ? e.getKey() : version.getName(),
                    version == null ? 0 : version.getVersion(), areas, experts.of(areas), e.getValue(),
                    (int) e.getValue().stream().filter(TaskView::mine).count()));
        }
        return new Desk(rows, total, mineCount, properties.on(), clock.instant().toString());
    }

    /**
     * What EdrakQi suggests for a gap's "Own it" form: the route, the owner function and why, from the live task that
     * waits on the gap; empty when none does.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<Map<String, Object>> gapSuggestion(String gapRef, CallerIdentity caller) {
        return tasks.live().stream()
                .filter(t -> Blockers.GAP.equals(t.kind()) && gapRef != null && gapRef.strip().equals(t.subject()))
                .filter(t -> caller.mayRead(Classification.valueOf(t.classification())))
                .filter(t -> t.suggested() != null && t.suggested().get("route") != null)
                .findFirst().map(t -> {
                    var out = new LinkedHashMap<String, Object>(t.suggested());
                    out.put("task", t.publicId());
                    return out;
                });
    }

    /** The experience a task is about, whatever its state. */
    public java.util.Optional<String> experienceOf(String taskRef) {
        return tasks.find(taskRef).map(ManufacturingTasks.Task::experienceRef);
    }

    /** The live tasks waiting on this caller, for "What needs you". */
    @Transactional(readOnly = true)
    public List<TaskView> mine(CallerIdentity caller) {
        var out = new ArrayList<TaskView>();
        for (var t : tasks.live()) {
            if (caller.mayRead(Classification.valueOf(t.classification())) && mine(t, caller)) {
                out.add(view(t, caller));
            }
        }
        return out;
    }

    @Transactional(readOnly = true)
    public java.util.Optional<TaskDetail> task(String publicId, CallerIdentity caller) {
        var found = tasks.find(publicId).filter(t -> caller.mayRead(Classification.valueOf(t.classification())));
        if (found.isEmpty()) {
            return java.util.Optional.empty();
        }
        var t = found.get();
        var drafts = new ArrayList<DraftView>();
        var register = suggestions.getIfAvailable();
        if (register != null) {
            for (var ref : t.draftRefs()) {
                if (!ref.startsWith("SUG-")) {
                    continue;
                }
                try {
                    var s = register.require(ref, caller);
                    drafts.add(new DraftView(s.ref(), s.kind().name(), s.text(), s.language(), s.detail(), s.seenIn(),
                            s.enrichmentRef(), s.createdAt() == null ? null : s.createdAt().toString(), s.affirmedBy(),
                            s.declinedBy()));
                } catch (RuntimeException unreadable) {
                    // A draft the caller may not read is not shown.
                }
            }
        }
        var choices = new ArrayList<Map<String, String>>();
        if (Blockers.PRINCIPLES.equals(t.kind())) {
            for (var p : constitution.confirmedPrinciples()) {
                choices.add(Map.of("code", p.getPrinciple().getCode(), "title", Objects.toString(p.getTitle(), "")));
            }
        }
        var name = experiences.findByPublicId(t.experienceRef())
                .flatMap(e -> versions.findByExperienceIdAndState(e.getId(), LifecycleState.CONFIRMED))
                .map(v -> v.getName()).orElse(t.experienceRef());
        var facet = t.subject() == null ? null : com.isc.edrak.review.ExperienceFacets.byCode(t.subject());
        var question = switch (t.kind()) {
            case Blockers.FACET -> facet == null ? null : facet.question();
            case Blockers.OUTCOME_METRIC -> "What would show the pain is gone — the metric, its unit, and whether "
                    + "higher or lower is better?";
            case Blockers.PRINCIPLES -> "Which of the Constitution's principles does it answer to?";
            default -> null;
        };
        return java.util.Optional.of(new TaskDetail(view(t, caller), name, drafts, tasks.rulings(t.id()), choices,
                ManufacturingEngine.EXPERT_KINDS.contains(t.kind()) && review.mayRule(caller, t),
                ManufacturingEngine.EXPERT_KINDS.contains(t.kind()) && review.mayConfirm(caller, t), question));
    }

    TaskView view(ManufacturingTasks.Task t, CallerIdentity caller) {
        var days = ChronoUnit.DAYS.between(t.since(), clock.instant());
        var next = next(t);
        return new TaskView(t.publicId(), t.experienceRef(), t.experienceVersion(), t.blocker(), t.kind(), t.subject(),
                t.detail(), t.state().name(), t.assigneeKind(), t.assignees(), mine(t, caller), t.draftRefs(),
                t.suggested(), t.since().toString(), days, t.nudges(),
                t.lastNudgedAt() == null ? null : t.lastNudgedAt().toString(), next[0], next[1]);
    }

    /** The next action, in words and as the console's action code. */
    static String[] next(ManufacturingTasks.Task t) {
        var drafted = t.draftRefs().stream().anyMatch(r -> r.startsWith("SUG-"));
        if (Blockers.FACET.equals(t.kind()) && t.suggested() != null && t.suggested().get("contradictions") != null) {
            // ADR-093 amendment 2: what covers the facet is disputed; resolving the contradiction is the next step.
            var rels = t.draftRefs().stream().filter(r -> r.startsWith("REL-")).toList();
            return new String[]{"Resolve the contradiction " + String.join(", ", rels) + ": in favour of the side "
                    + "that holds, or scope it; a person with authority over the area decides", "RESOLVE_CONTRADICTION"};
        }
        return switch (t.kind()) {
            case Blockers.FACET, Blockers.OUTCOME_METRIC, Blockers.PRINCIPLES -> t.state()
                    == ManufacturingTasks.State.WAITING && "AUTHORITY".equals(t.assigneeKind())
                    ? new String[]{"Confirm what stands for it, under What needs you", "ATTENTION"}
                    : drafted ? new String[]{"Review Helix's draft: accept, correct or reject it", "REVIEW"}
                    : t.state() == ManufacturingTasks.State.WAITING
                    ? new String[]{"Helix is drafting it; or write it in your own words now", "REVIEW"}
                    : new String[]{"Write it in your own words", "REVIEW"};
            case Blockers.PRINCIPLE_EVIDENCE, Blockers.VISION_EVIDENCE -> new String[]{"Show, in your own words, how "
                    + "this version answers it; a person confirms the evidence", "REVIEW"};
            case Blockers.ASSEMBLY -> t.state() == ManufacturingTasks.State.DRAFTED
                    ? new String[]{"Read the journey EdrakQi drafted and confirm it", "CONFIRM_ASSEMBLY"}
                    : t.state() == ManufacturingTasks.State.WAITING
                    ? new String[]{"Waits for a confirmed transaction pattern to draw the journey from", "JOURNEY"}
                    : new String[]{"Correct the journey on the experience's review", "JOURNEY"};
            case Blockers.DECISIONS -> new String[]{"Confirm the decision drafted with the journey", "CONFIRM_DECISION"};
            case Blockers.GAP -> new String[]{"Own it: the route and owner are suggested", "OWN_GAP"};
            case Blockers.PERSONAS -> new String[]{"Confirm every persona it serves", "PERSONAS"};
            case Blockers.TRANSACTION_PATTERN -> new String[]{"Nawaar brings it with the experts; a person confirms "
                    + "the pattern", "JOURNEY"};
            case Blockers.CRITIC -> new String[]{"Read the critic's findings on the review", "JOURNEY"};
            case Blockers.GATE -> new String[]{"Read EdrakQi's constitutional-gate verdict", "JOURNEY"};
            default -> new String[]{"Open the experience's review", "JOURNEY"};
        };
    }
}
