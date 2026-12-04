package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * EdrakQi's constitutional gate on an experience (ADR-068): its latest verdict, and a person's request to evaluate
 * it now. Served beside the journey, under the same routes.
 */
@RestController
@RequestMapping({"/api/v1/journeys", "/api/v1/console/journeys"})
public class ConstitutionalGateController {

    private final ConstitutionalGate gate;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final CallerIdentityResolver callerResolver;
    private final ConstitutionalGateVerdicts verdicts;
    private final com.isc.edrak.aspectauthority.CapabilityAuthorityProperties switches;
    private final GateBindings bindings;
    /** The full standing (ADR-103 G): the inputs read again, dry run, the design's approval. */
    private final GateStandings standings;

    public ConstitutionalGateController(ConstitutionalGate gate, ExperienceLifecycleService experiences,
                                        ExperienceVersionRepository versions, CallerIdentityResolver callerResolver,
                                        ConstitutionalGateVerdicts verdicts,
                                        com.isc.edrak.aspectauthority.CapabilityAuthorityProperties switches,
                                        GateBindings bindings, GateStandings standings) {
        this.bindings = bindings;
        this.standings = standings;
        this.verdicts = verdicts;
        this.switches = switches;
        this.gate = gate;
        this.experiences = experiences;
        this.versions = versions;
        this.callerResolver = callerResolver;
    }

    /** The verdicts list: how many of each, and the latest verdict on each experience the caller may read. */
    public record Verdicts(java.util.Map<String, Integer> counts, boolean dryRun, java.util.List<GateVerdict> verdicts) {
    }

    /**
     * The latest verdict on every experience the caller may read, newest first (ADR-089: in dry run every confirmed
     * experience has one, with the reasons it would not pass). {@code verdict} narrows to PASS, HOLD or FAIL.
     */
    @GetMapping("/constitutional-gate/verdicts")
    public Verdicts verdicts(@org.springframework.web.bind.annotation.RequestParam(name = "verdict", required = false) String verdict,
                             @org.springframework.web.bind.annotation.RequestParam(name = "limit", required = false) Integer limit) {
        var caller = callerResolver.current();
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading the constitutional gate takes the read scope.");
        }
        GateVerdict.Verdict only = null;
        if (verdict != null && !verdict.isBlank()) {
            try {
                only = GateVerdict.Verdict.valueOf(verdict.strip().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("verdict is PASS, HOLD or FAIL, not " + verdict + ".");
            }
        }
        var max = limit == null ? 200 : Math.max(1, Math.min(limit, 1000));
        var shown = verdicts.latestPerExperience(only, max).stream()
                .filter(l -> caller.mayRead(com.isc.edrak.common.Classification.valueOf(l.classification()))
                        && (l.confirmed() || caller.mayReadProposals()))
                .map(l -> l.verdict().forReader(caller)).toList();
        // What each is bound to, as the caller may see it (ADR-102 A): one read per kind for the whole list.
        shown = bindings.forReader(shown, caller);
        return new Verdicts(verdicts.latestCounts(), switches.on() && switches.dryRun(), shown);
    }

    /**
     * The latest verdict, with what it is bound to and whether that still holds (ADR-102 A: a stale verdict does not
     * count for manufacturing completion); 404 {@code NOT_EVALUATED} when the gate has not evaluated the experience yet.
     */
    @GetMapping("/{reference}/constitutional-gate")
    public GateVerdict latest(@PathVariable String reference) {
        var caller = callerResolver.current();
        var ref = readable(reference, caller);
        return gate.latest(ref).map(v -> bindings.forReader(v.withStanding(standings.standing(v)), caller)
                .forReader(caller)).orElseThrow(() -> new RefusedException("NOT_EVALUATED", 404, "EdrakQi's constitutional "
                + "gate has not evaluated " + ref + " yet.", "It is evaluated once the experience is ready to build, or "
                + "a person with validate authority asks (POST …/constitutional-gate/evaluate)."));
    }

    public record Evaluate(Long version) {
    }

    /**
     * Evaluate now. A person with the validate scope asks; an agent never does, since a PASS may lead EdrakQi to
     * qualify and hand over. Whether EdrakQi then acts is ADR-068's switch, not the asker's.
     */
    @PostMapping("/{reference}/constitutional-gate/evaluate")
    public GateVerdict evaluate(@PathVariable String reference, @RequestBody(required = false) Evaluate body) {
        var caller = callerResolver.current();
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Asking EdrakQi to evaluate its constitutional gate takes a person with "
                    + "the validate scope.");
        }
        var ref = readable(reference, caller);
        var verdict = gate.evaluate(ref, body == null ? null : body.version(), "asked by " + caller.subject(), false)
                .orElseThrow();
        return bindings.forReader(verdict.withStanding(standings.standing(verdict)), caller).forReader(caller);
    }

    /** The experience's public id, once the caller may read the version the journey reads. */
    private String readable(String reference, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading the constitutional gate takes the read scope.");
        }
        var e = experiences.require(reference);
        var all = versions.findByExperienceIdOrderByVersionAsc(e.getId());
        var v = all.stream().filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b)
                .orElse(all.isEmpty() ? null : all.get(all.size() - 1));
        if (v == null || !caller.mayRead(v.getClassification())
                || (v.getState() != LifecycleState.CONFIRMED && !caller.mayReadProposals())) {
            throw new ExperienceNotFoundException(reference);
        }
        return e.getPublicId();
    }
}
