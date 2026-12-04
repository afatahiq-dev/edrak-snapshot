package com.isc.edrak.api;

import com.isc.edrak.graph.GraphQueryService;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Relationship questions over the cognitive graph (specification section 10).
 */
@RestController
@RequestMapping("/api/v1/graph")
public class GraphController {

    private final GraphQueryService graphQueryService;
    private final com.isc.edrak.graph.ExperienceCompositionService composition;
    private final CallerIdentityResolver callerResolver;

    public GraphController(GraphQueryService graphQueryService,
                           com.isc.edrak.graph.ExperienceCompositionService composition,
                           CallerIdentityResolver callerResolver) {
        this.graphQueryService = graphQueryService;
        this.composition = composition;
        this.callerResolver = callerResolver;
    }

    /** "What policy governs this capability?" — the M6 definition of done. */
    @GetMapping("/capabilities/{capabilityRef}/governed-by")
    public List<GraphQueryService.GovernedByResult> governedBy(@PathVariable String capabilityRef) {
        return graphQueryService.whatGoverns(capabilityRef, callerResolver.current());
    }

    @GetMapping("/knowledge/{publicId}/connected")
    public List<GraphQueryService.NeighbourResult> connected(@PathVariable String publicId) {
        return graphQueryService.connectedTo(publicId, callerResolver.current());
    }

    /**
     * "What does this experience relate to, and how?" — the portfolio read as
     * a graph rather than a list.
     *
     * <p>Unlike {@code connected}, this answers from the canonical record
     * rather than the graph projection, and includes proposals for a caller
     * entitled to see them. Both differences are the point: the relation a
     * conversation perceived is proposed the moment the experience is
     * recorded, and a read that showed only confirmed edges would hide
     * exactly the ones waiting for a person.
     */
    @GetMapping("/experiences/{publicId}/relations")
    public List<com.isc.edrak.graph.ExperienceCompositionService.Related> relations(
            @PathVariable String publicId) {
        return composition.relationsOf(publicId, callerResolver.current());
    }
}
