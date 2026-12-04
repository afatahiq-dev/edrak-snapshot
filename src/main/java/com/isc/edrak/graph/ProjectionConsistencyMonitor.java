package com.isc.edrak.graph;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Notices when a projection has drifted (specification section 22, M11:
 * "projection rebuild automation"; section 25: "Rebuild ... automated and
 * tested").
 *
 * <p>The rebuild has existed since M3 and could always be run. What was missing
 * is the part that makes it an operational control rather than a button:
 * something that notices drift without being asked. A projection that falls
 * behind does not fail — it answers, and answers less. Recall returns fewer
 * results, a traversal misses an edge, and nothing anywhere reports an error.
 * That is the failure mode this exists for.
 *
 * <p>It does not rebuild automatically, and that is deliberate. A rebuild wipes
 * and redraws the graph; doing that unattended in response to a number that
 * might be wrong — a slow projector mid-drain looks exactly like drift — trades
 * a quiet degradation for a loud one. The monitor publishes the difference and
 * an operator decides.
 */
@Component
public class ProjectionConsistencyMonitor {

    private static final Logger log = LoggerFactory.getLogger(ProjectionConsistencyMonitor.class);

    private final GraphRebuildService rebuildService;
    private final ProjectionMonitorProperties properties;
    private final AtomicLong edgeDrift = new AtomicLong();
    private final AtomicLong nodeDrift = new AtomicLong();
    private final AtomicLong graphAvailable = new AtomicLong();

    public ProjectionConsistencyMonitor(GraphRebuildService rebuildService,
                                        ProjectionMonitorProperties properties,
                                        MeterRegistry meterRegistry) {
        this.rebuildService = rebuildService;
        this.properties = properties;
        // Published rather than logged. A log line about drift is read after
        // someone already suspects a problem; a gauge is what an alert watches.
        meterRegistry.gauge("edrak.projection.graph.edge.drift", edgeDrift, AtomicLong::get);
        meterRegistry.gauge("edrak.projection.graph.node.drift", nodeDrift, AtomicLong::get);
        meterRegistry.gauge("edrak.projection.graph.available", graphAvailable, AtomicLong::get);
    }

    /**
     * The initial delay is not politeness, it is correctness.
     *
     * <p>At startup the projector has not drained yet and the graph legitimately
     * lags canonical state, so a check that runs immediately reports drift that
     * is real at that instant and gone a few seconds later. Alerting on it would
     * page someone on every restart and deploy, which is the fastest way to
     * teach a team to ignore this signal.
     */
    @Scheduled(fixedDelayString = "${edrak.projection.monitor.interval:PT5M}",
            initialDelayString = "${edrak.projection.monitor.initial-delay:PT2M}")
    public void check() {
        if (!properties.enabled()) {
            return;
        }
        try {
            var report = rebuildService.checkConsistency();
            graphAvailable.set(report.graphAvailable() ? 1 : 0);
            if (!report.graphAvailable()) {
                // Not drift. Section 19 makes a degraded projection a
                // recall-quality problem rather than an outage, and reporting
                // it as inconsistency would send an operator to rebuild a graph
                // that is merely unreachable.
                edgeDrift.set(0);
                nodeDrift.set(0);
                log.debug("Cognitive graph is unreachable; consistency not evaluated.");
                return;
            }

            var edges = report.relationshipsInGraph() - report.expectedRelationships();
            // Nodes are a lower bound: Domain, Persona and Outcome nodes have no
            // canonical row (section 6.1), so more in the graph than expected is
            // normal and fewer is the only direction worth reporting.
            var nodes = Math.min(0, report.nodesInGraph() - report.expectedNodes());
            edgeDrift.set(edges);
            nodeDrift.set(nodes);

            if (edges != 0 || nodes != 0) {
                log.warn("Cognitive graph has drifted from canonical state: {} edge(s) and "
                                + "{} node(s) out. Canonical memory is unaffected; recall and "
                                + "traversal are degraded until a rebuild. Run "
                                + "POST /api/v1/admin/projections/graph/rebuild.",
                        edges, nodes);
            }
        } catch (RuntimeException failure) {
            // The monitor must never take the service down. It exists to report
            // a degradation, and a monitor that fails loudly enough to matter
            // has become one.
            log.warn("Projection consistency check failed: {}", failure.getMessage());
        }
    }

    public long edgeDrift() {
        return edgeDrift.get();
    }
}
