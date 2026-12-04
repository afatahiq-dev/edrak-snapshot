package com.isc.edrak.semantic;

import com.isc.edrak.common.Classification;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.ValueFactory;
import io.qdrant.client.VectorsFactory;
import io.qdrant.client.grpc.Collections.CreateCollection;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.PayloadSchemaType;
import io.qdrant.client.grpc.Collections.VectorParams;
import io.qdrant.client.grpc.Collections.VectorsConfig;
import io.qdrant.client.grpc.Common.Filter;
import io.qdrant.client.grpc.JsonWithInt.Value;
import io.qdrant.client.grpc.Points;
import io.qdrant.client.grpc.Points.PointStruct;
import io.qdrant.client.grpc.Points.SearchPoints;
import io.qdrant.client.grpc.Points.WithPayloadSelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Qdrant implementation of {@link SemanticIndex} (specification section 9).
 *
 * <p>Two design points are worth stating, because both are governance rather
 * than performance decisions.
 *
 * <p><strong>Filters run inside the index.</strong> Section 17 forbids a search
 * path that bypasses authorization. Filtering after retrieval would mean the
 * index had already returned identifiers of records the caller may not know
 * exist, and would let a top-k budget be spent entirely on rows that are then
 * discarded. So lifecycle state, classification and domain are payload filters
 * evaluated by Qdrant.
 *
 * <p><strong>The point id is the canonical object id.</strong> One knowledge
 * entry has one point, so re-projecting replaces it rather than accumulating a
 * point per version and leaving superseded text discoverable.
 */
public class QdrantSemanticIndex implements SemanticIndex {

    private static final Logger log = LoggerFactory.getLogger(QdrantSemanticIndex.class);

    /**
     * Payload fields that carry a filter (section 9.3: "Create Qdrant payload
     * indexes for fields used in authorization/lifecycle/domain filters").
     */
    private static final Map<String, PayloadSchemaType> INDEXED_FIELDS = Map.of(
            SemanticPayload.STATE, PayloadSchemaType.Keyword,
            SemanticPayload.CLASSIFICATION, PayloadSchemaType.Keyword,
            SemanticPayload.DOMAIN, PayloadSchemaType.Keyword,
            SemanticPayload.OWNER_FUNCTION, PayloadSchemaType.Keyword,
            SemanticPayload.OBJECT_TYPE, PayloadSchemaType.Keyword,
            SemanticPayload.CANONICAL_PUBLIC_ID, PayloadSchemaType.Keyword,
            SemanticPayload.AUTHORITY_LEVEL, PayloadSchemaType.Integer);

    private final QdrantClient client;
    private final QdrantProperties properties;

    public QdrantSemanticIndex(QdrantClient client, QdrantProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public void ensureCollection(EmbeddingProfile profile) {
        if (collectionExists()) {
            return;
        }
        var vectorParams = VectorParams.newBuilder()
                .setSize(profile.dimension())
                // Cosine, because the profile normalises vectors: with unit
                // vectors cosine and dot product agree, and cosine stays correct
                // if a future profile does not normalise.
                .setDistance(Distance.Cosine)
                .build();
        await(client.createCollectionAsync(CreateCollection.newBuilder()
                .setCollectionName(properties.collectionName())
                .setVectorsConfig(VectorsConfig.newBuilder().setParams(vectorParams).build())
                .build()), "create collection");
        INDEXED_FIELDS.forEach(this::createPayloadIndex);
        log.info("Created semantic collection {} for embedding profile {}.",
                properties.collectionName(), profile.projectionCompatibilityId());
    }

    @Override
    public void dropCollection() {
        if (!collectionExists()) {
            return;
        }
        await(client.deleteCollectionAsync(properties.collectionName()), "delete collection");
    }

    @Override
    public boolean collectionExists() {
        return await(client.collectionExistsAsync(properties.collectionName()),
                "collection exists");
    }

    @Override
    public long countPoints() {
        return collectionExists()
                ? await(client.countAsync(properties.collectionName()), "count points")
                : 0L;
    }

    @Override
    public long countPoints(Collection<com.isc.edrak.governance.LifecycleState> states) {
        if (!collectionExists()) {
            return 0L;
        }
        var filter = Filter.newBuilder()
                .addMust(ConditionFactory.matchKeywords(SemanticPayload.STATE,
                        states.stream().map(Enum::name).toList()))
                .build();
        return await(client.countAsync(properties.collectionName(), filter, true),
                "count points by state");
    }

    @Override
    public void upsert(SemanticPoint point) {
        var struct = PointStruct.newBuilder()
                .setId(PointIdFactory.id(point.pointId()))
                .setVectors(VectorsFactory.vectors(point.vector()))
                .putAllPayload(toPayload(point.payload()))
                .build();
        await(client.upsertAsync(properties.collectionName(), List.of(struct)), "upsert point");
    }

    @Override
    public void delete(Collection<UUID> canonicalObjectIds) {
        if (canonicalObjectIds.isEmpty()) {
            return;
        }
        var ids = canonicalObjectIds.stream().map(PointIdFactory::id).toList();
        await(client.deleteAsync(properties.collectionName(), ids), "delete points");
    }

    @Override
    public List<SemanticCandidate> search(float[] queryVector, SemanticSearchFilter filter,
                                          int limit) {
        if (!collectionExists()) {
            // A missing collection is degraded recall, not an error: canonical
            // memory still answers, and the rebuild command restores the index.
            log.warn("Semantic collection {} does not exist; returning no candidates.",
                    properties.collectionName());
            return List.of();
        }
        var request = SearchPoints.newBuilder()
                .setCollectionName(properties.collectionName())
                .addAllVector(toFloatList(queryVector))
                .setFilter(toFilter(filter))
                .setLimit(limit)
                .setWithPayload(WithPayloadSelector.newBuilder().setEnable(true).build())
                .build();
        var scored = await(client.searchAsync(request), "search");
        var candidates = new ArrayList<SemanticCandidate>(scored.size());
        for (var point : scored) {
            var payload = point.getPayloadMap();
            var objectId = payload.get(SemanticPayload.CANONICAL_OBJECT_ID);
            if (objectId == null) {
                continue;
            }
            var publicId = payload.get(SemanticPayload.CANONICAL_PUBLIC_ID);
            var version = payload.get(SemanticPayload.VERSION);
            candidates.add(new SemanticCandidate(
                    UUID.fromString(objectId.getStringValue()),
                    publicId == null ? null : publicId.getStringValue(),
                    version == null ? 0L : version.getIntegerValue(),
                    point.getScore()));
        }
        return candidates;
    }

    /**
     * The dense vector of a scrolled point, or {@code null} if it has none this
     * adapter can read.
     *
     * <p>Qdrant answers in one of several shapes and the wire format has moved,
     * so this reads the shape rather than assuming one. A {@code VectorOutput}
     * carries its payload either in the {@code dense} branch of its oneof -
     * what a 1.19 server sends - or, from older servers, in the deprecated
     * flat {@code data} field. Asking only for {@code data} compiles, runs,
     * and returns nothing at all against a current server.
     *
     * <p>Sparse and multi-dense vectors are not a dense vector and are not
     * coerced into one; a named-vector collection is read only when the name is
     * unambiguous. In every case the answer is {@code null} and the caller
     * counts it, because the one thing this must never do is look like an empty
     * plane.
     */
    private float[] denseVectorOf(Points.RetrievedPoint point) {
        if (!point.hasVectors()) {
            return null;
        }
        var vectors = point.getVectors();
        Points.VectorOutput single = null;
        if (vectors.hasVector()) {
            single = vectors.getVector();
        } else if (vectors.hasVectors() && vectors.getVectors().getVectorsCount() == 1) {
            // A single named vector is unambiguous; several are not, and
            // guessing which plane a measurement belongs to is worse than
            // declining to measure.
            single = vectors.getVectors().getVectorsMap().values().iterator().next();
        }
        if (single == null) {
            return null;
        }
        var data = switch (single.getVectorCase()) {
            case DENSE -> single.getDense().getDataList();
            case VECTOR_NOT_SET -> single.getDataList();
            case SPARSE, MULTI_DENSE -> List.<Float>of();
        };
        if (data.isEmpty()) {
            return null;
        }
        var vector = new float[data.size()];
        for (var i = 0; i < data.size(); i++) {
            vector[i] = data.get(i);
        }
        return vector;
    }

    @Override
    public List<SampledPoint> samplePoints(SemanticSearchFilter filter, int limit) {
        if (!collectionExists()) {
            return List.of();
        }
        var request = Points.ScrollPoints.newBuilder()
                .setCollectionName(properties.collectionName())
                .setFilter(toFilter(filter))
                .setLimit(limit)
                .setWithPayload(WithPayloadSelector.newBuilder().setEnable(true).build())
                .setWithVectors(Points.WithVectorsSelector.newBuilder().setEnable(true).build())
                .build();
        var response = await(client.scrollAsync(request), "scroll vectors");
        var points = new ArrayList<SampledPoint>(response.getResultCount());
        var unreadable = 0;
        for (var point : response.getResultList()) {
            var vector = denseVectorOf(point);
            if (vector == null) {
                unreadable++;
                continue;
            }
            var payload = point.getPayloadMap();
            var objectId = payload.get(SemanticPayload.CANONICAL_OBJECT_ID);
            var publicId = payload.get(SemanticPayload.CANONICAL_PUBLIC_ID);
            points.add(new SampledPoint(
                    objectId == null ? null : UUID.fromString(objectId.getStringValue()),
                    publicId == null ? null : publicId.getStringValue(),
                    vector));
        }
        if (unreadable > 0) {
            // Never silently. A sample that silently loses its vectors reads as
            // an empty plane, and an empty plane reads as "the corpus is too
            // small" - which is what happened between 1 and 2 October 2026: the
            // read asked for the legacy `data` field, a 1.19 server answered in
            // `dense`, every point was dropped, and the distinctiveness gate
            // reported INSUFFICIENT_SAMPLE over a plane holding thirteen points.
            log.warn("Sampled {} point(s) from collection {} but {} carried no readable dense vector; "
                            + "the plane will measure smaller than it is.",
                    response.getResultCount(), properties.collectionName(), unreadable);
        }
        return points;
    }

    /**
     * Builds the hard gates. Classification becomes an allowed-set match rather
     * than a comparison, because a keyword index cannot order values: the set
     * of classifications at or below the caller's clearance is computed here and
     * matched exactly.
     */
    private Filter toFilter(SemanticSearchFilter filter) {
        var builder = Filter.newBuilder();
        builder.addMust(ConditionFactory.matchKeyword(
                SemanticPayload.OBJECT_TYPE, filter.objectType()));
        builder.addMust(ConditionFactory.matchKeywords(SemanticPayload.STATE,
                filter.states().stream().map(Enum::name).toList()));
        builder.addMust(ConditionFactory.matchKeywords(SemanticPayload.CLASSIFICATION,
                readableClassifications(filter.maxClassification())));
        if (!filter.domains().isEmpty()) {
            builder.addMust(ConditionFactory.matchKeywords(
                    SemanticPayload.DOMAIN, filter.domains()));
        }
        return builder.build();
    }

    private List<String> readableClassifications(Classification clearance) {
        var allowed = clearance == null ? Classification.PUBLIC : clearance;
        return java.util.Arrays.stream(Classification.values())
                .filter(allowed::isAtLeastAsSensitiveAs)
                .map(Enum::name)
                .toList();
    }

    private void createPayloadIndex(String field, PayloadSchemaType type) {
        await(client.createPayloadIndexAsync(properties.collectionName(), field, type,
                        null, true, null, properties.timeout()),
                "create payload index " + field);
    }

    private Map<String, Value> toPayload(Map<String, Object> payload) {
        var converted = new java.util.LinkedHashMap<String, Value>();
        payload.forEach((key, raw) -> converted.put(key, toValue(raw)));
        return converted;
    }

    private Value toValue(Object raw) {
        return switch (raw) {
            case null -> ValueFactory.nullValue();
            case String string -> ValueFactory.value(string);
            case Integer integer -> ValueFactory.value(integer.longValue());
            case Long number -> ValueFactory.value(number);
            case Double number -> ValueFactory.value(number);
            case Boolean flag -> ValueFactory.value(flag);
            case List<?> list -> ValueFactory.list(list.stream().map(this::toValue).toList());
            default -> ValueFactory.value(String.valueOf(raw));
        };
    }

    private List<Float> toFloatList(float[] vector) {
        var values = new ArrayList<Float>(vector.length);
        for (var value : vector) {
            values.add(value);
        }
        return values;
    }

    private <T> T await(Future<T> future, String operation) {
        try {
            return future.get(properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SemanticIndexException("Interrupted during " + operation, exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new SemanticIndexException("Semantic index failed to " + operation, exception);
        }
    }
}
