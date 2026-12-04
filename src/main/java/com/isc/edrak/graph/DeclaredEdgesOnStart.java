package com.isc.edrak.graph;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Once the process is ready, redraws the edges confirmed experiences, knowledge and personas declare (IN_DOMAIN,
 * SERVES, USES_PRINCIPLE). Idempotent: an edge already drawn is merged, not
 * duplicated. On 7 November 2026 production's graph held 287 nodes and no edge, because these links lived only as
 * lists on the nodes; this brings a graph drawn before them up to date without an administrator's rebuild.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.graph", name = "redraw-declared-on-start", havingValue = "true",
        matchIfMissing = true)
class DeclaredEdgesOnStart {

    private static final Logger log = LoggerFactory.getLogger(DeclaredEdgesOnStart.class);

    private final GraphProjector projector;
    private final CognitiveGraph graph;

    DeclaredEdgesOnStart(GraphProjector projector, CognitiveGraph graph) {
        this.projector = projector;
        this.graph = graph;
    }

    @EventListener(ApplicationReadyEvent.class)
    void redraw() {
        try {
            if (!graph.isAvailable()) {
                return;
            }
            var drawn = projector.redrawDeclaredEdges();
            log.info("The graph's declared edges were redrawn: {} edges, {} in the graph now.", drawn,
                    graph.countRelationships());
        } catch (RuntimeException failed) {
            log.warn("The graph's declared edges were not redrawn: {}", failed.getMessage());
        }
    }
}
