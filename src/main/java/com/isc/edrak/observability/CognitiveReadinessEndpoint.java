package com.isc.edrak.observability;

import com.isc.edrak.semantic.ProjectionRebuildService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.stereotype.Component;

/**
 * Whether Edrak can actually answer, as opposed to whether it has started.
 *
 * <p>A deployment reports readiness the moment Tomcat binds a port, which is
 * true and useless. The seeded business rules are written straight into
 * canonical memory by migration and bypass the outbox that drives projection, so
 * a freshly deployed instance answers every question lexically and finds nothing
 * semantically until somebody runs a rebuild — and nothing said so. The FMCG
 * validation met exactly that instance: five confirmed rules, zero points in the
 * index, and a service reporting itself healthy.
 *
 * <p><strong>Deliberately not a {@code HealthIndicator}.</strong> Making it one
 * put the aggregate into {@code OUT_OF_SERVICE} whenever the index was
 * incomplete, and {@code /actuator/health} is what the readiness probe reads —
 * which would take an instance out of rotation over a derived store. This
 * repository already settled that question when it disabled the Neo4j indicator
 * for the same reason: canonical reads, writes and governance are unaffected by
 * an empty index, so the instance is serving and should keep serving. What it
 * cannot do is the discovery half of its job, and that is an operator's problem
 * rather than a load balancer's.
 *
 * <p>So it is its own endpoint, which a deploy script or an operator asks
 * explicitly: {@code GET /actuator/cognitive}. Distinguishing "started" from
 * "able to find things" is the whole point, and a signal that cannot be read
 * separately does not distinguish them.
 */
@Component
@Endpoint(id = "cognitive")
public class CognitiveReadinessEndpoint {

    private static final Logger log = LoggerFactory.getLogger(CognitiveReadinessEndpoint.class);

    private final ProjectionRebuildService rebuildService;

    public CognitiveReadinessEndpoint(ProjectionRebuildService rebuildService) {
        this.rebuildService = rebuildService;
    }

    @ReadOperation
    public CognitiveReadiness readiness() {
        try {
            var report = rebuildService.checkConsistency();
            var semanticReady = report.isConsistent();
            return new CognitiveReadiness(
                    semanticReady ? "COGNITIVE_READY" : "CANONICAL_READY",
                    true,
                    semanticReady,
                    semanticReady,
                    report.embeddingProfile(),
                    semanticReady ? "CONSISTENT" : "INCOMPLETE",
                    report.confirmedVersions(),
                    report.projectedVersions(),
                    report.pointsInIndex(),
                    report.missing(),
                    report.stale(),
                    report.failed(),
                    report.workingVersions(),
                    report.workingPoints(),
                    report.withheldVersions(),
                    report.lastSuccessfulProjection(),
                    report.lastRebuild(),
                    semanticReady ? null
                            : ("%d version(s) are absent from the semantic index and "
                                    + "%d are stale, so discovery is lexical only. Edrak is "
                                    + "answering; it is not yet finding.")
                                    .formatted(report.missing(), report.stale()),
                    semanticReady ? null
                            : "POST /api/v1/admin/projections/semantic/rebuild as a human "
                                    + "identity holding the edrak.validate scope. "
                                    + "See docs/runbooks/projection-rebuild.md.");
        } catch (RuntimeException unreachable) {
            // Not merely empty: it cannot be asked. Those call for different
            // actions, so they are reported differently.
            log.warn("Semantic consistency could not be established: {}",
                    unreachable.getMessage());
            return new CognitiveReadiness("CANONICAL_READY", true, false, false,
                    null, "UNREACHABLE", -1, -1, -1, -1, -1, -1, -1, -1, -1, null, null,
                    "The semantic index could not be reached, so whether it is consistent is "
                            + "unknown. Recall degrades to lexical search and says so.",
                    "Check the semantic store is up, then GET "
                            + "/api/v1/admin/projections/semantic/consistency.");
        }
    }

    /**
     * @param state           the highest readiness reached: CANONICAL_READY when
     *                        the store of record answers, COGNITIVE_READY when
     *                        discovery works too
     * @param workingVersions experiences with a proposal in progress that working
     *                        memory must hold (ADR-033); counted into missing/stale
     * @param workingPoints   working-memory points the index holds
     * @param withheldVersions confirmed or proposed versions the projection
     *                        ceiling keeps out of a managed provider's index
     *                        (ADR-052); neither missing nor counted in
     *                        canonicalConfirmedVersions
     * @param reason          why it is not COGNITIVE_READY, or null when it is
     * @param remedy          what to do about it, or null. A readiness signal
     *                        that does not say what to do is an alert
     */
    public record CognitiveReadiness(String state, boolean canonicalReady, boolean semanticReady,
                                     boolean cognitiveReady, String embeddingProfile,
                                     String projectionStatus, int canonicalConfirmedVersions,
                                     long projectedVersions, long pointsInIndex,
                                     int missingVersions, int staleVersions, long failedVersions,
                                     int workingVersions, long workingPoints, int withheldVersions,
                                     String lastSuccessfulProjection, String lastRebuild,
                                     String reason, String remedy) {
    }
}
