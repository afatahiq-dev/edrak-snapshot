package com.isc.edrak.api;

import com.isc.edrak.graph.GraphRebuildService;
import com.isc.edrak.outbox.ParkedOutboxService;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.semantic.ProjectionRebuildService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Projection operations (specification sections 19 and 20.1).
 *
 * <p>Rebuild and consistency check are exposed as endpoints because section 19
 * makes them mandatory operational commands. An operator who can only rebuild
 * by redeploying does not have a rebuild procedure.
 */
@RestController
@RequestMapping("/api/v1/admin/projections")
public class ProjectionAdminController {

    private final ProjectionRebuildService rebuildService;
    private final GraphRebuildService graphRebuildService;
    private final CallerIdentityResolver callerResolver;
    private final ParkedOutboxService parkedOutbox;

    public ProjectionAdminController(ProjectionRebuildService rebuildService,
                                     GraphRebuildService graphRebuildService,
                                     CallerIdentityResolver callerResolver,
                                     ParkedOutboxService parkedOutbox) {
        this.rebuildService = rebuildService;
        this.graphRebuildService = graphRebuildService;
        this.callerResolver = callerResolver;
        this.parkedOutbox = parkedOutbox;
    }

    /** Wipes the semantic index and rebuilds it from canonical memory. */
    @PostMapping("/semantic/rebuild")
    public ProjectionRebuildService.RebuildReport rebuild() {
        return rebuildService.rebuild(callerResolver.current());
    }

    /** Compares the index against canonical state without changing either. */
    @GetMapping("/semantic/consistency")
    public ProjectionRebuildService.ConsistencyReport consistency() {
        return rebuildService.checkConsistency();
    }

    /** Wipes the cognitive graph and rebuilds it (section 20.1). */
    @PostMapping("/graph/rebuild")
    public GraphRebuildService.GraphRebuildReport rebuildGraph() {
        return graphRebuildService.rebuild(callerResolver.current());
    }

    @GetMapping("/graph/consistency")
    public GraphRebuildService.GraphConsistencyReport graphConsistency() {
        return graphRebuildService.checkConsistency();
    }

    /** Outbox events set aside after failing too many times in a row. */
    @GetMapping("/outbox/parked")
    public java.util.List<ParkedOutboxService.ParkedEvent> parked() {
        return parkedOutbox.list(callerResolver.current());
    }

    /** Puts every parked event back in the queue with its attempts reset. */
    @PostMapping("/outbox/parked/retry")
    public java.util.Map<String, Integer> retryParked() {
        return java.util.Map.of("requeued", parkedOutbox.retryAll(callerResolver.current()));
    }
}
