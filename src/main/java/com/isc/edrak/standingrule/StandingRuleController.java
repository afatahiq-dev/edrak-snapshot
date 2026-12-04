package com.isc.edrak.standingrule;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * Standing rules (ADR-075): the rules per area and who confirmed them, the areas kept manual, what the rules did
 * (verdicts and the day's digest), and the undo. REST only; there is no MCP tool, because no agent proposes, confirms
 * or undoes a rule.
 */
@RestController
@RequestMapping("/api/v1/standing-rules")
public class StandingRuleController {

    private final StandingRuleService service;
    private final CallerIdentityResolver callerResolver;

    public StandingRuleController(StandingRuleService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    /**
     * @param enabled whether the rules are evaluated at all ({@code EDRAK_STANDING_RULES_ENABLED})
     * @param dryRun  whether they only record what they would do ({@code EDRAK_STANDING_RULES_DRY_RUN})
     * @param rules   every version of every rule
     */
    public record RulesResponse(boolean enabled, boolean dryRun, List<StandingRuleRecords.RuleView> rules) {
    }

    @GetMapping
    public RulesResponse list() {
        var rules = service.rules(callerResolver.current());
        return new RulesResponse(service.properties().enabled(), service.properties().dryRun(), rules);
    }

    /** Every version of one rule, in order. */
    @GetMapping("/{ref}")
    public List<StandingRuleRecords.RuleView> get(@PathVariable String ref) {
        return service.history(ref, callerResolver.current());
    }

    /**
     * @param domainCode                        the area the rule covers
     * @param minDistinctPeople                 at least 2 (default 2)
     * @param allowOnePersonPlusConfirmedSource one person suffices beside a matching confirmed source (default true)
     * @param ceiling                           PUBLIC or INTERNAL (default INTERNAL)
     * @param dailyCap                          1 to 1000 (default 20)
     */
    public record ProposeRequest(@NotBlank String domainCode, Integer minDistinctPeople,
                                 Boolean allowOnePersonPlusConfirmedSource, Classification ceiling, Integer dailyCap,
                                 String note) {
    }

    /** A person or EdrakQi proposes; an agent is refused. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StandingRuleRecords.RuleView propose(@Valid @RequestBody ProposeRequest request) {
        return service.propose(new StandingRuleService.ProposeRule(request.domainCode(), request.minDistinctPeople(),
                request.allowOnePersonPlusConfirmedSource(), request.ceiling(), request.dailyCap(), request.note()),
                callerResolver.current());
    }

    public record DecisionRequest(@NotBlank String reason) {
    }

    /** A person with validate authority over the rule's area; agents and EdrakQi are refused. */
    @PostMapping("/{ref}/versions/{version}/confirm")
    public StandingRuleRecords.RuleView confirm(@PathVariable String ref, @PathVariable long version,
                                                @Valid @RequestBody DecisionRequest request) {
        return service.confirm(ref, version, request.reason(), callerResolver.current());
    }

    @PostMapping("/{ref}/versions/{version}/suspend")
    public StandingRuleRecords.RuleView suspend(@PathVariable String ref, @PathVariable long version,
                                                @Valid @RequestBody DecisionRequest request) {
        return service.suspend(ref, version, request.reason(), callerResolver.current());
    }

    @PostMapping("/{ref}/versions/{version}/retire")
    public StandingRuleRecords.RuleView retire(@PathVariable String ref, @PathVariable long version,
                                               @Valid @RequestBody DecisionRequest request) {
        return service.retire(ref, version, request.reason(), callerResolver.current());
    }

    // ------------------------------------------------------------- exclusions

    @GetMapping("/exclusions")
    public List<StandingRuleRecords.Exclusion> exclusions() {
        return service.exclusions(callerResolver.current());
    }

    public record ExclusionRequest(@NotBlank String domainCode, @NotBlank String reason) {
    }

    /** Keeps an area manual; a person with root authority. Suspends the area's confirmed rule. */
    @PostMapping("/exclusions")
    @ResponseStatus(HttpStatus.CREATED)
    public StandingRuleRecords.Exclusion keepManual(@Valid @RequestBody ExclusionRequest request) {
        return service.keepManual(request.domainCode(), request.reason(), callerResolver.current());
    }

    /** Releases an area so a rule may be proposed for it; a person with root authority, saying why if they will. */
    @DeleteMapping("/exclusions/{domainCode}")
    public StandingRuleRecords.Exclusion release(@PathVariable String domainCode,
                                                 @RequestParam(required = false) String reason) {
        return service.release(domainCode, reason == null || reason.isBlank() ? "No reason given." : reason,
                callerResolver.current());
    }

    // --------------------------------------------------------------- verdicts

    /** Newest first; filter by rule ({@code RUL-}), verdict and day (UTC, ISO date). */
    @GetMapping("/verdicts")
    public List<StandingRuleRecords.VerdictView> verdicts(
            @RequestParam(required = false) String rule,
            @RequestParam(required = false) RuleVerdict verdict,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
        return service.verdicts(rule, verdict, day, callerResolver.current());
    }

    @GetMapping("/verdicts/{ref}")
    public StandingRuleRecords.VerdictView verdict(@PathVariable String ref) {
        return service.verdict(ref, callerResolver.current());
    }

    /** One day (UTC, default today): confirmed, would confirm (dry run), asked, undone, and every verdict. */
    @GetMapping("/digest")
    public StandingRuleService.Digest digest(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
        return service.digest(day, callerResolver.current());
    }

    /** Archives what a rule confirmed; a person with authority over the knowledge, saying why. */
    @PostMapping("/verdicts/{ref}/undo")
    public StandingRuleRecords.VerdictView undo(@PathVariable String ref, @Valid @RequestBody DecisionRequest request) {
        return service.undo(ref, request.reason(), callerResolver.current());
    }
}
