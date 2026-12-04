package com.isc.edrak.semantic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The semantic index when it is switched off.
 *
 * <p>Every environment runs without a semantic index before M3 reaches it, and
 * an index is an optional accelerator rather than a source of truth (ADR-001).
 * Giving the port a real no-op implementation keeps the rest of the graph
 * identical in both cases: the projector, the rebuild command and search all
 * exist and behave sensibly, they simply have nothing to talk to.
 *
 * <p>Searching returns no candidates rather than failing. Canonical memory
 * still answers every direct question; only discovery is unavailable.
 */
public class DisabledSemanticIndex implements SemanticIndex {

    private static final Logger log = LoggerFactory.getLogger(DisabledSemanticIndex.class);

    public DisabledSemanticIndex() {
        log.info("Semantic index is disabled; projection and semantic search are inactive.");
    }

    @Override
    public void ensureCollection(EmbeddingProfile profile) {
        // Nothing to create.
    }

    @Override
    public void dropCollection() {
        // Nothing to drop.
    }

    @Override
    public boolean collectionExists() {
        return false;
    }

    @Override
    public long countPoints() {
        return 0L;
    }

    @Override
    public long countPoints(java.util.Collection<com.isc.edrak.governance.LifecycleState> states) {
        return 0L;
    }

    @Override
    public void upsert(SemanticPoint point) {
        // Deliberately silent: an event still gets marked published, because
        // there is no index falling behind for it to catch up with.
    }

    @Override
    public void delete(Collection<UUID> canonicalObjectIds) {
        // Nothing to delete.
    }

    @Override
    public List<SemanticCandidate> search(float[] queryVector, SemanticSearchFilter filter,
                                          int limit) {
        return List.of();
    }

    @Override
    public List<SampledPoint> samplePoints(SemanticSearchFilter filter, int limit) {
        // No plane, so no background to measure. Callers read an empty sample
        // as "no defensible distribution", which is the honest answer here.
        return List.of();
    }
}
