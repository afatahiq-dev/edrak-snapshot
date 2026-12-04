package com.isc.edrak.api;

import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.common.Classification;
import com.isc.edrak.objective.DraftObjectiveCommand;
import com.isc.edrak.objective.ExitCriteria;
import com.isc.edrak.objective.InteractionObjective;
import com.isc.edrak.objective.ObjectiveKind;
import com.isc.edrak.objective.ObjectiveMovement;
import com.isc.edrak.objective.ObjectiveService;
import com.isc.edrak.objective.ObjectiveState;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Interaction Objectives (BAIP-001 §6, §11 step 3; ADR-054).
 *
 * <p>A business agent, EdrakQi or a person drafts; a person with authority
 * over the domain approves. Approving and abandoning take the validate scope at
 * the gate, and the service narrows both to a person with authority over the
 * objective's domain. Evaluating the exit criteria against a map changes
 * nothing, so it takes only the read scope.
 */
@RestController
@RequestMapping("/api/v1/objectives")
public class ObjectiveController {

    private final ObjectiveService objectives;
    private final CallerIdentityResolver callerResolver;

    public ObjectiveController(ObjectiveService objectives, CallerIdentityResolver callerResolver) {
        this.objectives = objectives;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ObjectiveResponse draft(@RequestBody DraftObjectiveRequest request) {
        return ObjectiveResponse.from(objectives.draft(request.toCommand(), callerResolver.current()));
    }

    /** Objectives the caller may see, newest first; {@code state} and {@code domain} narrow it. */
    @GetMapping
    public List<ObjectiveResponse> list(@RequestParam(required = false) ObjectiveState state,
                                        @RequestParam(required = false) String domain) {
        return objectives.list(state, domain, callerResolver.current()).stream().map(ObjectiveResponse::from).toList();
    }

    /** The closed set of rules an exit criterion may name, with their parameters and defaults. */
    @GetMapping("/exit-rules")
    public List<ExitCriteria.RuleKind> exitRules() {
        return ExitCriteria.KINDS;
    }

    /** Every version of one objective the caller may see, oldest first. */
    @GetMapping("/{reference}")
    public ObjectiveHistory history(@PathVariable String reference) {
        var versions = objectives.versions(reference, callerResolver.current()).stream().map(ObjectiveResponse::from).toList();
        var inForce = versions.stream().filter(v -> v.state().equals("APPROVED") || v.state().equals("ACTIVE"))
                .map(ObjectiveResponse::version).findFirst().orElse(null);
        return new ObjectiveHistory(reference, inForce, versions);
    }

    @GetMapping("/{reference}/versions/{version}")
    public ObjectiveResponse version(@PathVariable String reference, @PathVariable int version) {
        return ObjectiveResponse.from(objectives.get(reference, version, callerResolver.current()));
    }

    /** A new DRAFT version (§6.3: a change is a new version, approved again). */
    @PostMapping("/{reference}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ObjectiveResponse draftVersion(@PathVariable String reference, @RequestBody DraftObjectiveRequest request) {
        return ObjectiveResponse.from(objectives.draftVersion(reference, request.toCommand(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/approve")
    public ObjectiveResponse approve(@PathVariable String reference, @PathVariable int version,
                                     @Valid @RequestBody ValidationRequest request) {
        return ObjectiveResponse.from(objectives.approve(reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/abandon")
    public ObjectiveResponse abandon(@PathVariable String reference, @PathVariable int version,
                                     @Valid @RequestBody ValidationRequest request) {
        return ObjectiveResponse.from(objectives.abandon(reference, version, request.reason(), callerResolver.current()));
    }

    /**
     * Decides every exit criterion against the decomposition map given
     * (BAIP-001 §5.2 shape). Nothing is stored or changed.
     */
    @PostMapping("/{reference}/versions/{version}/evaluate")
    public Evaluation evaluate(@PathVariable String reference, @PathVariable int version,
                               @RequestBody EvaluateRequest request) {
        var verdicts = objectives.evaluate(reference, version, request.map(), callerResolver.current());
        return new Evaluation(reference, version, verdicts.stream().allMatch(ExitCriteria.Verdict::met),
                verdicts.stream().filter(ExitCriteria.Verdict::met).count(), verdicts.size(), verdicts,
                CorrelationId.current());
    }

    // ── wire shapes (BAIP-001 §6.2) ───────────────────────────────────────────

    public record Scope(List<String> inScope, List<String> outOfScope, Classification classificationCeiling,
                        List<String> components) {
    }

    public record Expert(String function, String expertise, String language) {
    }

    public record Budget(Integer maxMinutes, Integer maxTurns, Integer maxDirectivesPerMinute) {
    }

    public record Constitution(String eoc, String sha256) {
    }

    /** A draft, in §6.2's shape without the fields a person or EdrakQi fills in. */
    public record DraftObjectiveRequest(ObjectiveMovement movement, ObjectiveKind kind, String statement,
                                        String domain, Scope scope, Expert expert,
                                        List<Map<String, Object>> exitCriteria, Budget budget,
                                        String carriesForward) {
        DraftObjectiveCommand toCommand() {
            var s = scope == null ? new Scope(null, null, null, null) : scope;
            var e = expert == null ? new Expert(null, null, null) : expert;
            var b = budget == null ? new Budget(null, null, null) : budget;
            return new DraftObjectiveCommand(movement, kind, statement, domain, s.inScope(), s.outOfScope(),
                    s.classificationCeiling(), s.components(), e.function(), e.expertise(), e.language(),
                    exitCriteria, b.maxMinutes(), b.maxTurns(), b.maxDirectivesPerMinute(), carriesForward);
        }
    }

    /**
     * One version, in §6.2's shape. {@code approvedBy} is
     * {@code FUNCTION:subject}; {@code constitution} is the Operating
     * Constitution pinned at approval, null before approval or when none was
     * adopted.
     */
    public record ObjectiveResponse(String ref, int version, String state, String movement, String kind,
                                    String statement, String domain, Scope scope, Expert expert,
                                    List<Map<String, Object>> exitCriteria, Budget budget,
                                    String draftedBy, String draftedByActor, Instant draftedAt,
                                    String approvedBy, Instant approvedAt, String approvalReason,
                                    Constitution constitution, String carriesForward, List<String> sessions,
                                    Instant activeSince, Instant endedAt, String endedBy, String endReason,
                                    Integer supersededByVersion) {

        static ObjectiveResponse from(InteractionObjective o) {
            return new ObjectiveResponse(o.getPublicId(), o.getVersion(), o.getState().name(), o.getMovement().name(),
                    o.getKind().name(), o.getStatement(), o.getDomainCode(),
                    new Scope(o.getInScope(), o.getOutOfScope(), o.getClassificationCeiling(), o.getFocusComponents()),
                    new Expert(o.getExpertFunction(), o.getExpertExpertise(), o.getExpertLanguage()),
                    o.getExitCriteria(),
                    new Budget(o.getBudgetMaxMinutes(), o.getBudgetMaxTurns(), o.getBudgetMaxDirectivesPerMinute()),
                    o.getDraftedBy(), o.getDraftedByActor(), o.getDraftedAt(),
                    o.getApprovedBy() == null ? null : o.getApprovedByFunction() + ":" + o.getApprovedBy(),
                    o.getApprovedAt(), o.getApprovalReason(),
                    o.getEocRef() == null ? null : new Constitution(o.getEocRef(), o.getEocSha256()),
                    o.getCarriesForward(), o.getSessions(), o.getActiveSince(), o.getEndedAt(), o.getEndedBy(),
                    o.getEndReason(), o.getSupersededByVersion());
        }
    }

    /** @param inForce the version sessions run under now, or null */
    public record ObjectiveHistory(String ref, Integer inForce, List<ObjectiveResponse> versions) {
    }

    /** @param map the decomposition map, BAIP-001 §5.2 */
    public record EvaluateRequest(Map<String, Object> map) {
    }

    public record Evaluation(String ref, int version, boolean met, long criteriaMet, int criteria,
                             List<ExitCriteria.Verdict> verdicts, String correlationId) {
    }
}
