package com.isc.edrak.review;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The experience as a review — its lifecycle in the Constitution's order, for a console's journey page.
 *
 * <p>Served at {@code /api/v1/journeys}; the console's route is kept as an alias on the same handler.
 */
@RestController
@RequestMapping({"/api/v1/journeys", "/api/v1/console/journeys"})
public class ExperienceJourneyController {

    private final ExperienceJourneyService journeys;
    private final BuildHandoverService handover;
    private final CallerIdentityResolver callerResolver;
    private final ManufacturingBoard board;

    public ExperienceJourneyController(ExperienceJourneyService journeys, BuildHandoverService handover, CallerIdentityResolver callerResolver,
                                       ManufacturingBoard board) {
        this.journeys = journeys;
        this.handover = handover;
        this.callerResolver = callerResolver;
        this.board = board;
    }

    /** The state machine of an experience: every state, whose act moves it on, and where on the console. */
    @GetMapping("/lifecycle")
    public List<ExperienceLifecycle.State> lifecycle() {
        return ExperienceLifecycle.STATES;
    }

    /** The whole manufacturing line: who takes part, the pain's states, the experience's, and whose act moves each. */
    @GetMapping("/manufacturing-line")
    public ManufacturingLine.Line manufacturingLine() {
        return ManufacturingLine.line();
    }

    /** ECD-001: the facets every experience must cover, so the page and the agent read one vocabulary. */
    @GetMapping("/facets")
    public List<ExperienceFacets.Facet> facets() {
        return ExperienceFacets.ALL;
    }

    /**
     * The manufacturing board: every experience the caller may read, revealed ones included, at the stage its journey
     * reads — with who made it, whose act it waits on, since when, and what keeps it from the next stage. Gated as the
     * list is: clearance per experience, proposals only to a caller who may read them, reveals only one's own unless so.
     */
    @GetMapping("/board")
    public List<ManufacturingBoard.Card> board() {
        return board.board(callerResolver.current());
    }

    /**
     * @param note           what the person says to the builder, kept on the request
     * @param overrideReason the person's written reason for handing over a version EdrakQi's constitutional gate did
     *                       not pass (ADR-068 amendment 1). Read only under {@code edrak.handover.gate-mode=REQUIRE_REASON};
     *                       never accepted on a mandatory requirement or an assembly bound to another version
     */
    public record HandOver(String note, String overrideReason) {
    }

    /**
     * The person's act: hand an approved, verified experience to the builder. Refused with the blocking checks
     * otherwise, and, by {@code edrak.handover.gate-mode}, 409 when the constitutional gate has not passed this version
     * ({@code GATE_NOT_PASSED}, {@code GATE_NOT_RUN}, {@code MANDATORY_REQUIREMENT_FAILED}) or the assembly is bound to
     * another version ({@code ASSEMBLY_ON_ANOTHER_VERSION}); the 409 body says whether an {@code overrideReason} would
     * carry it.
     */
    @PostMapping("/{reference}/build-request")
    @ResponseStatus(HttpStatus.CREATED)
    public BuildRequestStore.Row handOver(@PathVariable String reference, @RequestBody(required = false) HandOver body) {
        return handover.handOver(reference, body == null ? null : body.note(), body == null ? null : body.overrideReason(),
                callerResolver.current());
    }

    public record Withdraw(String reason) {
    }

    @PostMapping("/build-requests/{publicId}/withdraw")
    public BuildRequestStore.Row withdraw(@PathVariable String publicId, @RequestBody(required = false) Withdraw body) {
        return handover.withdraw(publicId, body == null ? null : body.reason(), callerResolver.current());
    }

    @GetMapping
    public List<ExperienceJourneyService.Summary> all() {
        return journeys.all(callerResolver.current());
    }

    @GetMapping("/{reference}")
    public ExperienceJourneyService.Journey one(@PathVariable String reference) {
        return journeys.journey(reference, callerResolver.current());
    }
}
