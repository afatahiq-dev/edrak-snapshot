package com.isc.edrak.geometry;

import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.SemanticIndex;
import com.isc.edrak.semantic.SemanticSearchFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Runs a probe set through the same encoder and the same index a conversation
 * uses.
 *
 * <p>"The same" is the entire value of this class, so it is worth saying how
 * it is achieved: the runner holds the injected {@code EmbeddingModel} and
 * {@code SemanticIndex} beans, which are the recording decorators over the
 * real ones. It embeds and searches exactly as recall does, and the captures
 * fall out of the same two ports that capture a conversation. There is no
 * second code path here that could measure something recall would not do.
 *
 * <p>The caller's clearance is applied to the probe search unchanged. A probe
 * is a question asked of the same governed store by a real identity, not a
 * back door into it.
 */
final class GeometryProbeRunner {

    private static final Logger log = LoggerFactory.getLogger(GeometryProbeRunner.class);

    private final EmbeddingModel embeddingModel;
    private final SemanticIndex semanticIndex;
    private final GeometryRecorder recorder;
    private final GeometryProperties properties;
    private final Clock clock;

    GeometryProbeRunner(EmbeddingModel embeddingModel, SemanticIndex semanticIndex,
                        GeometryRecorder recorder, GeometryProperties properties, Clock clock) {
        this.embeddingModel = embeddingModel;
        this.semanticIndex = semanticIndex;
        this.recorder = recorder;
        this.properties = properties;
        this.clock = clock;
    }

    ProbeRunReport run(ProbeSet set, CallerIdentity caller, Integer topK) {
        var violations = set.describeViolations();
        if (!violations.isEmpty()) {
            return new ProbeRunReport(null, set.name(), set.probes().size(), 0, 0, violations);
        }
        var runId = "probe-" + set.name().toLowerCase(Locale.ROOT) + "-"
                + Long.toHexString(clock.instant().toEpochMilli());
        var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        var limit = topK == null || topK <= 0 ? properties.probeTopK() : topK;
        var filter = new SemanticSearchFilter(List.of(LifecycleState.CONFIRMED),
                caller.clearance(), set.domains(), today, set.objectType());

        var problems = new ArrayList<String>();
        var encoded = 0;
        var searched = 0;
        var ordinal = 0;
        for (var probe : set.probes()) {
            ordinal++;
            // Each probe is its own turn of the run, so the export orders them
            // the way the set was written and nothing is concatenated.
            var turn = new GeometryTurn("PROBE", runId, GeometryCapture.CaseSource.PROBE,
                    ordinal, runId, probe.language());
            turn.probe(new GeometryCapture.ProbeRef(set.name(), probe.id(), probe.factor(),
                    probe.baseline()));
            GeometryTurn.open(turn);
            try {
                var vector = embeddingModel.embedQuery(probe.text());
                encoded++;
                semanticIndex.search(vector, filter, limit);
                searched++;
            } catch (RuntimeException failure) {
                // One probe that cannot be encoded or searched must not lose
                // the rest of the set; the capture of the failure is already
                // written by the port that failed.
                log.warn("Probe {} of set {} did not complete.", probe.id(), set.name());
                problems.add("Probe " + probe.id() + " did not complete: "
                        + failure.getClass().getSimpleName());
            } finally {
                recorder.flushPending(turn);
                GeometryTurn.close();
            }
        }
        return new ProbeRunReport(runId, set.name(), set.probes().size(), encoded, searched,
                List.copyOf(problems));
    }

    /**
     * What a run did. The vectors are not in here: they are in the capture
     * table, and the export is how they leave.
     */
    record ProbeRunReport(String runId, String setName, int probes, int encoded, int searched,
                          List<String> problems) {
    }
}
