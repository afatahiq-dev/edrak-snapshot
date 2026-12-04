package com.isc.edrak.geometry;

import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.semantic.EmbeddingProfile;
import com.isc.edrak.semantic.SemanticCandidate;
import com.isc.edrak.semantic.SemanticIndex;
import com.isc.edrak.semantic.SemanticPoint;
import com.isc.edrak.semantic.SemanticSearchFilter;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The index, watched.
 *
 * <p>The other half of a query lands here: the collection, the metric, the
 * top-k the index was actually asked for, and what came back with the score
 * the index actually reported. The decorator returns the delegate's own list,
 * unsorted, untrimmed, unwrapped — a search that behaves differently because
 * it is being observed is not evidence about anything.
 *
 * <p>A failing search is recorded too, and then rethrown unchanged. Recall
 * treats an index outage as degraded discovery rather than an error, and an
 * evidence set that quietly omits the failures would make an outage look like
 * an enterprise that knows nothing.
 */
final class RecordingSemanticIndex implements SemanticIndex {

    private final SemanticIndex delegate;
    private final GeometryRecorder recorder;

    RecordingSemanticIndex(SemanticIndex delegate, GeometryRecorder recorder) {
        this.delegate = delegate;
        this.recorder = recorder;
    }

    SemanticIndex delegate() {
        return delegate;
    }

    @Override
    public List<SemanticCandidate> search(float[] queryVector, SemanticSearchFilter filter,
                                          int limit) {
        List<SemanticCandidate> candidates;
        try {
            candidates = delegate.search(queryVector, filter, limit);
        } catch (RuntimeException failure) {
            recorder.noteSearch(queryVector, filter, limit, List.of(), true);
            throw failure;
        }
        recorder.noteSearch(queryVector, filter, limit, candidates, false);
        return candidates;
    }

    @Override
    public void ensureCollection(EmbeddingProfile profile) {
        delegate.ensureCollection(profile);
    }

    @Override
    public void dropCollection() {
        delegate.dropCollection();
    }

    @Override
    public boolean collectionExists() {
        return delegate.collectionExists();
    }

    @Override
    public long countPoints() {
        return delegate.countPoints();
    }

    @Override
    public long countPoints(Collection<LifecycleState> states) {
        return delegate.countPoints(states);
    }

    @Override
    public void upsert(SemanticPoint point) {
        delegate.upsert(point);
    }

    @Override
    public void delete(Collection<UUID> canonicalObjectIds) {
        delegate.delete(canonicalObjectIds);
    }

    /**
     * Passed straight through, unrecorded: this is a read of the plane for the
     * background measurement, not a query anyone asked, and recording it as
     * one would put thousands of phantom searches into the geometry capture.
     */
    @Override
    public List<SampledPoint> samplePoints(SemanticSearchFilter filter, int limit) {
        return delegate.samplePoints(filter, limit);
    }
}
