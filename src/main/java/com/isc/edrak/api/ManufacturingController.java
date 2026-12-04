package com.isc.edrak.api;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.manufacturing.AreaExperts;
import com.isc.edrak.manufacturing.ExpertReview;
import com.isc.edrak.manufacturing.ManufacturingDesk;
import com.isc.edrak.manufacturing.ManufacturingEngine;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The Manufacturing desk and the area experts (ADR-093): what each confirmed experience waits on, whom, and the
 * expert's ruling on a draft. Reading is for a person who may read proposals; ruling is the area's expert's or an
 * authority's (checked by the service); naming an expert is for a person who may validate in the area.
 */
@RestController
@RequestMapping("/api/v1/manufacturing")
public class ManufacturingController {

    private final ManufacturingDesk desk;
    private final ManufacturingEngine engine;
    private final ExpertReview review;
    private final AreaExperts experts;
    private final CallerIdentityResolver callerResolver;
    private final com.isc.edrak.manufacturing.GapRegisters registers;

    public ManufacturingController(ManufacturingDesk desk, ManufacturingEngine engine, ExpertReview review,
                                   AreaExperts experts, CallerIdentityResolver callerResolver,
                                   com.isc.edrak.manufacturing.GapRegisters registers) {
        this.desk = desk;
        this.engine = engine;
        this.review = review;
        this.experts = experts;
        this.callerResolver = callerResolver;
        this.registers = registers;
    }

    private CallerIdentity reader() {
        var caller = callerResolver.current();
        if (!caller.mayReadProposals()) {
            throw new NotAuthorizedException("The Manufacturing desk reads proposals and drafts; it needs the propose "
                    + "or validate scope.");
        }
        return caller;
    }

    /** Every confirmed experience with what it waits on; {@code mine=true} for what waits on the caller only. */
    @GetMapping
    public ManufacturingDesk.Desk manufacturingDesk(@RequestParam(name = "mine", required = false) Boolean mine) {
        return desk.desk(reader(), Boolean.TRUE.equals(mine));
    }

    @GetMapping("/tasks/{publicId}")
    public ManufacturingDesk.TaskDetail manufacturingTask(@PathVariable String publicId) {
        return desk.task(publicId, reader()).orElseThrow(() -> new RefusedException("TASK_NOT_FOUND", 404,
                "No manufacturing task " + publicId + ".", "Read the Manufacturing desk.", null));
    }

    /** The expert accepts a draft (as it is, or corrected), or files the blocker in their own words. */
    @PostMapping("/tasks/{publicId}/accept")
    public ExpertReview.Ruled acceptDraft(@PathVariable String publicId,
                                     @RequestBody(required = false) ExpertReview.Ruling body) {
        var caller = callerResolver.current();
        var ruled = review.accept(publicId, body, caller);
        walkAfter(publicId);
        return ruled;
    }

    /**
     * Ruling A6: what the consistency check finds for the words a ruling would file, before the expert presses Accept.
     * Files nothing. Null when the ruling files nothing external (own words, principles).
     */
    @PostMapping("/tasks/{publicId}/check")
    public com.isc.edrak.manufacturing.ConsistencyCheck.ConsistencyResult checkDraft(@PathVariable String publicId,
                                                                          @RequestBody(required = false) ExpertReview.Ruling body) {
        return review.check(publicId, body, callerResolver.current());
    }

    public record Rejection(String suggestion, String reason) {
    }

    @PostMapping("/tasks/{publicId}/reject")
    public ExpertReview.Ruled rejectDraft(@PathVariable String publicId, @RequestBody Rejection body) {
        var caller = callerResolver.current();
        var ruled = review.reject(publicId, body == null ? null : body.suggestion(),
                body == null ? null : body.reason(), caller);
        walkAfter(publicId);
        return ruled;
    }

    public record Walk(String experience) {
    }

    /** A person asks the engine to walk one experience now, and reads what it found. */
    @PostMapping("/walk")
    public ManufacturingEngine.WalkResult walkExperience(@RequestBody Walk body) {
        var caller = reader();
        if (caller.isAgent()) {
            throw new NotAuthorizedException("A person asks the engine to walk an experience; an agent's changes wake "
                    + "it on their own.");
        }
        if (body == null || body.experience() == null || body.experience().isBlank()) {
            throw new RefusedException("EXPERIENCE_REQUIRED", 422, "Name the experience to walk.",
                    "Send experience: EXP-….", "experience");
        }
        return engine.walk(body.experience().strip());
    }

    /**
     * ADR-093 amendment 2: closes every OPEN or PROPOSED acquisition request whose facet the record already shows
     * COVERED, citing the covering evidence; never one whose facet is not covered. Idempotent; returns what it closed
     * and why; audited. Not run on its own. edrak.admin, never an agent.
     */
    @PostMapping("/reconcile-acquisitions")
    public com.isc.edrak.manufacturing.GapRegisters.Reconciliation reconcileAcquisitions() {
        return registers.reconcile(callerResolver.current());
    }

    /** What EdrakQi suggests for a gap's owner: pre-fills the "Own it" form; accepting stays the person's act. */
    @GetMapping("/gap-suggestions/{gap}")
    public java.util.Map<String, Object> gapSuggestion(@PathVariable String gap) {
        return desk.gapSuggestion(gap, reader()).orElseThrow(() -> new RefusedException("NO_GAP_SUGGESTION", 404,
                "EdrakQi has no suggestion for " + gap + ".", "Choose the route and owner yourself.", null));
    }

    @GetMapping("/area-experts")
    public List<AreaExperts.AreaExpert> areaExperts(@RequestParam(name = "area", required = false) String area) {
        reader();
        return area == null || area.isBlank() ? experts.all() : experts.of(List.of(area.strip()));
    }

    public record Naming(String area, String personSub, String personName, String reason) {
    }

    @PostMapping("/area-experts")
    public AreaExperts.AreaExpert nameAreaExpert(@RequestBody Naming body) {
        var caller = callerResolver.current();
        return experts.name(caller, body == null ? null : body.area(), body == null ? null : body.personSub(),
                body == null ? null : body.personName(), body == null ? null : body.reason());
    }

    public record Authorizing(String area, String actor, String actorType, List<String> actions, String source,
                              java.time.Instant from, java.time.Instant to, String reason) {
    }

    /** ADR-103 amendment 2, Q1/Q2: a named person or agent may validate in an area, on a stated authority. */
    @PostMapping("/area-experts/authority")
    public AreaExperts.AreaExpert authorizeAreaExpert(@RequestBody Authorizing body) {
        var caller = callerResolver.current();
        if (body == null) {
            throw new IllegalArgumentException("Send the area, the actor, the actions and the source.");
        }
        return experts.authorize(caller, body.area(), body.actor(), body.actorType(), body.actions(), body.source(),
                body.from(), body.to(), body.reason());
    }

    @PostMapping("/area-experts/remove")
    public AreaExperts.AreaExpert removeAreaExpert(@RequestBody Naming body) {
        var caller = callerResolver.current();
        return experts.remove(caller, body == null ? null : body.area(), body == null ? null : body.personSub(),
                body == null ? null : body.reason()).orElseThrow(() -> new RefusedException("EXPERT_NOT_NAMED", 404,
                "That person is not named expert for that area.", "Read the area's experts.", null));
    }

    /** After a ruling, the task's experience is walked again, so the desk shows what the ruling changed. */
    private void walkAfter(String taskRef) {
        desk.experienceOf(taskRef).ifPresent(ref -> {
            try {
                engine.walk(ref);
            } catch (RuntimeException notNow) {
                // The ruling stands; the next sweep reads it.
            }
        });
    }
}
