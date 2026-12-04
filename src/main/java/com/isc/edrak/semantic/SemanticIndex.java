package com.isc.edrak.semantic;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The semantic index (specification section 9).
 *
 * <p>A derived store, never authoritative (ADR-001). Everything it holds is
 * reconstructable from PostgreSQL, and section 20.1 makes that a tested
 * property rather than an aspiration.
 */
public interface SemanticIndex {

    /**
     * Creates the collection and its payload indexes if absent, sized for the
     * given profile. Idempotent.
     */
    void ensureCollection(EmbeddingProfile profile);

    /** Removes the collection entirely. Used by rebuild and by tests. */
    void dropCollection();

    boolean collectionExists();

    long countPoints();

    /**
     * Points in the given lifecycle states only (ADR-033). Institutional and
     * working memory share one collection; the counts an operator reads must
     * not.
     */
    long countPoints(Collection<com.isc.edrak.governance.LifecycleState> states);

    void upsert(SemanticPoint point);

    void delete(Collection<UUID> canonicalObjectIds);

    /**
     * @param filter hard gates applied inside the index, not after it
     * @return candidate canonical identifiers, best first
     */
    List<SemanticCandidate> search(float[] queryVector, SemanticSearchFilter filter, int limit);

    /**
     * The stored vectors of the points a filter selects — not a search, a read
     * of the plane itself (ruling R-A2, 2026-10-01).
     *
     * <p>It exists so that EdrakQi can measure the background similarity of its
     * own projection: how near any two unrelated objects in this corpus sit,
     * under this embedding profile. Without that measurement a threshold on
     * cosine is a number from somewhere else — on 1 October a floor of 0.50 was
     * being applied to a corpus where 95% of unrelated pairs already scored
     * above it.
     *
     * <p>Returns at most {@code limit} points in no guaranteed order; callers
     * treat it as a sample, not an enumeration. Identity travels with the
     * vector because the shadow resonance probe needs to know which experience
     * a vector belongs to, and a second read of the plane to find out would be
     * the same query twice.
     */
    List<SampledPoint> samplePoints(SemanticSearchFilter filter, int limit);

    /** One point of the plane, as stored. */
    record SampledPoint(UUID canonicalObjectId, String canonicalPublicId, float[] vector) {
    }
}
