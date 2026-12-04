package com.isc.edrak.review;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * A build request after the builder acknowledged it (ADR-089): read it with its delivery evidence and runs; a person
 * accepts the delivered build into service (LIVE); a person decides whether it relieved the pain. The builder's own
 * acts (BUILDING, BUILT, an outcome proposed) are over MCP. Served beside the journey, under the same routes.
 */
@RestController
@RequestMapping({"/api/v1/journeys", "/api/v1/console/journeys"})
public class BuildDeliveryController {

    private final BuildDeliveryService delivery;
    private final BuildOutcomeService outcomes;
    private final CallerIdentityResolver callerResolver;

    public BuildDeliveryController(BuildDeliveryService delivery, BuildOutcomeService outcomes,
                                   CallerIdentityResolver callerResolver) {
        this.delivery = delivery;
        this.outcomes = outcomes;
        this.callerResolver = callerResolver;
    }

    /**
     * A build request with where it got to: its delivery evidence, its runs and its outcomes. Read only by a caller
     * whose clearance covers what the build carries; the people's words on its outcomes only by who may hear them.
     */
    public record BuildView(BuildRequestStore.Row request, long runs, List<BuildOutcomeService.Row> outcomes) {
    }

    @GetMapping("/build-requests/{publicId}")
    public BuildView one(@PathVariable String publicId) {
        var caller = callerResolver.current();
        var row = delivery.require(publicId, caller);
        return new BuildView(row, delivery.runs(row.publicId()), outcomes.forBuild(row.publicId(), caller));
    }

    public record Live(String note) {
    }

    /** A person with authority over the experience's areas accepts the delivered (BUILT) build into service. */
    @PostMapping("/build-requests/{publicId}/live")
    public BuildRequestStore.Row live(@PathVariable String publicId, @RequestBody(required = false) Live body) {
        return delivery.live(publicId, body == null ? null : body.note(), callerResolver.current());
    }

    public record Decide(String reason) {
    }

    @PostMapping("/build-outcomes/{ref}/confirm")
    public BuildOutcomeService.Row confirm(@PathVariable String ref, @RequestBody(required = false) Decide body) {
        return outcomes.confirm(ref, body == null ? null : body.reason(), callerResolver.current());
    }

    @PostMapping("/build-outcomes/{ref}/reject")
    public BuildOutcomeService.Row reject(@PathVariable String ref, @RequestBody(required = false) Decide body) {
        return outcomes.reject(ref, body == null ? null : body.reason(), callerResolver.current());
    }
}
