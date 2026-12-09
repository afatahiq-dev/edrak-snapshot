package com.isc.edrak.pain.semantic;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.ProjectionCeiling;
import com.isc.edrak.semantic.QdrantProperties;
import com.isc.edrak.semantic.QdrantSemanticIndex;
import com.isc.edrak.semantic.SemanticIndex;
import com.isc.edrak.semantic.SemanticPayload;
import com.isc.edrak.semantic.SemanticPoint;
import com.isc.edrak.semantic.SemanticSearchFilter;
import io.qdrant.client.QdrantClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ADR-046 amendment 4: the pain index. The newest version of each live pain (PROPOSED or CONFIRMED, not archived, not
 * merged) is embedded, statement alone, into a Qdrant collection of its own ({@code edrak_pain_v1}). Recall never reads
 * it, and it never enters the memory collection or A1 (ruling M(c)).
 *
 * <p>PostgreSQL stays canonical: {@code pain_semantic_point} says which version of which pain is in the index and under
 * which embedding profile, so the index can be dropped and rebuilt at any time. A pain above the managed projection
 * ceiling is never embedded. When a pain is indexed, the nearest other live pain of its area is kept beside it, for
 * the Knowledge Office's list of twins; nothing is merged.
 *
 * <p>Available only when {@code edrak.pain.semantic-intake.enabled}, the semantic index is on (a Qdrant client exists)
 * and an embedding model is configured.
 */
@Service
public class PainSemanticIndex {

    private static final Logger log = LoggerFactory.getLogger(PainSemanticIndex.class);

    public static final String OBJECT_TYPE_PAIN = "PAIN";
    private static final List<LifecycleState> LIVE = List.of(LifecycleState.PROPOSED, LifecycleState.CONFIRMED);
    private static final int BATCH = 64;

    /** The nearest live pain of an area to some words, and its cosine. */
    public record Nearest(String pain, double cosine) {
    }

    /** What one sweep did. */
    public record Synced(boolean available, int indexed, int removed, int refused, boolean rebuilt) {
        static final Synced OFF = new Synced(false, 0, 0, 0, false);
    }

    private final PainSemanticProperties properties;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<EmbeddingModel> models;
    private final ProjectionCeiling ceiling;
    private final Clock clock;
    private final SemanticIndex index;

    public PainSemanticIndex(PainSemanticProperties properties, JdbcTemplate jdbc, ObjectProvider<EmbeddingModel> models,
                             ProjectionCeiling ceiling, Clock clock, ObjectProvider<QdrantClient> clients,
                             QdrantProperties qdrant) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.models = models;
        this.ceiling = ceiling;
        this.clock = clock;
        // Ruling M(c), C-13: the pain index never shares the collection recall reads, by whatever name it is
        // configured (PainSemanticProperties refuses only the default name).
        if (properties.collection().equals(qdrant.collectionName())) {
            throw new IllegalStateException("edrak.pain.semantic-intake.collection (" + properties.collection()
                    + ") is the memory collection recall reads (edrak.semantic.collection-name): the pain index "
                    + "never shares it (ruling M(c)).");
        }
        var client = qdrant.enabled() ? clients.getIfAvailable() : null;
        this.index = client == null ? null : new QdrantSemanticIndex(client, new QdrantProperties(qdrant.enabled(),
                qdrant.host(), qdrant.port(), qdrant.useTls(), qdrant.apiKey(), properties.collection(),
                qdrant.timeout(), qdrant.searchLimit(), qdrant.breakerFailureThreshold(),
                qdrant.breakerOpenDuration()));
    }

    public boolean enabled() {
        return properties.enabled();
    }

    /** Whether the index can be used now: switched on, with a semantic index and an embedding model. */
    public boolean available() {
        return properties.enabled() && index != null && models.getIfAvailable() != null;
    }

    public String profile() {
        var model = models.getIfAvailable();
        return model == null ? null : model.profile().projectionCompatibilityId();
    }

    /** Whether text of this classification may be sent to the embedding provider. */
    public boolean admits(Classification classification) {
        var model = models.getIfAvailable();
        return model != null && ceiling.admits(model.profile(), classification);
    }

    /**
     * Brings the index level with the register: pains no longer live are removed, and live pains whose newest version
     * is not yet indexed are embedded, at most {@code most} a sweep. A changed embedding profile drops the collection
     * and starts again.
     */
    public Synced sync() {
        if (!available()) {
            return Synced.OFF;
        }
        var model = models.getObject();
        var profile = model.profile();
        var profileId = profile.projectionCompatibilityId();
        var rebuilt = false;
        var stale = jdbc.queryForObject("select count(*) from pain_semantic_point where profile <> ?", Long.class,
                profileId);
        if (stale != null && stale > 0) {
            log.info("The embedding profile is now {}; the pain index is dropped and rebuilt.", profileId);
            index.dropCollection();
            jdbc.update("delete from pain_semantic_point");
            rebuilt = true;
        }
        index.ensureCollection(profile);

        var gone = jdbc.queryForList("""
                select sp.pain_id from pain_semantic_point sp
                join pain p on p.id = sp.pain_id
                join lateral (select v.state from pain_version v where v.pain_id = p.id
                              order by v.version desc limit 1) v on true
                where p.archived_at is not null or p.merged_into is not null
                   or v.state not in ('PROPOSED', 'CONFIRMED')""", UUID.class);
        if (!gone.isEmpty()) {
            index.delete(gone);
            for (var id : gone) {
                jdbc.update("delete from pain_semantic_point where pain_id = ?", id);
            }
        }

        var due = jdbc.query("""
                select p.id, p.public_id, v.version, v.area_code, v.state, v.classification, v.statement
                from pain p
                join lateral (select * from pain_version x where x.pain_id = p.id
                              order by x.version desc limit 1) v on true
                left join pain_semantic_point sp on sp.pain_id = p.id
                where p.archived_at is null and p.merged_into is null and v.state in ('PROPOSED', 'CONFIRMED')
                  and (sp.pain_id is null or sp.version <> v.version)
                order by v.proposed_at, p.public_id
                limit ?""", (rs, n) -> new Due(rs.getObject("id", UUID.class), rs.getString("public_id"),
                rs.getInt("version"), rs.getString("area_code"), rs.getString("state"),
                rs.getString("classification"), rs.getString("statement")), properties.most());
        var admitted = new ArrayList<Due>();
        var refused = 0;
        for (var d : due) {
            if (ceiling.admits(profile, classificationOf(d.classification()))) {
                admitted.add(d);
            } else {
                refused++;
            }
        }
        var indexed = 0;
        for (var from = 0; from < admitted.size(); from += BATCH) {
            var batch = admitted.subList(from, Math.min(admitted.size(), from + BATCH));
            List<float[]> vectors;
            try {
                vectors = model.embedDocuments(batch.stream().map(Due::statement).toList());
            } catch (RuntimeException failure) {
                log.warn("Embedding {} pain(s) for the pain index failed; tried again next sweep: {}", batch.size(),
                        failure.getMessage());
                break;
            }
            for (var i = 0; i < batch.size(); i++) {
                index.upsert(point(batch.get(i), vectors.get(i)));
            }
            for (var i = 0; i < batch.size(); i++) {
                var d = batch.get(i);
                var twin = nearest(vectors.get(i), d.area(), Classification.RESTRICTED, d.ref());
                jdbc.update("""
                        insert into pain_semantic_point (pain_id, pain_public_id, version, area_code, profile,
                            twin_pain_public_id, twin_cosine, indexed_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (pain_id) do update set version = excluded.version,
                            area_code = excluded.area_code, profile = excluded.profile,
                            twin_pain_public_id = excluded.twin_pain_public_id, twin_cosine = excluded.twin_cosine,
                            indexed_at = excluded.indexed_at""",
                        d.id(), d.ref(), d.version(), d.area(), profileId, twin == null ? null : twin.pain(),
                        twin == null ? null : cosine(twin.cosine()), Timestamp.from(clock.instant()));
                indexed++;
            }
        }
        if (indexed > 0 || !gone.isEmpty() || refused > 0) {
            log.info("Pain index: {} indexed, {} removed, {} above the projection ceiling left out.", indexed,
                    gone.size(), refused);
        }
        return new Synced(true, indexed, gone.size(), refused, rebuilt);
    }

    /**
     * The live pain of this area nearest to these words, other than {@code except}; null when none, or when the index
     * is not available. The words are embedded and nothing is stored.
     */
    public Nearest nearest(String statement, String area, Classification clearance, String except) {
        if (!available() || statement == null || statement.isBlank()) {
            return null;
        }
        return nearest(models.getObject().embedDocument(statement.strip()), area, clearance, except);
    }

    private Nearest nearest(float[] vector, String area, Classification clearance, String except) {
        var filter = new SemanticSearchFilter(LIVE, clearance, List.of(area), null, OBJECT_TYPE_PAIN);
        for (var candidate : index.search(vector, filter, 3)) {
            if (candidate.canonicalPublicId() != null && !candidate.canonicalPublicId().equals(except)) {
                return new Nearest(candidate.canonicalPublicId(), candidate.score());
            }
        }
        return null;
    }

    /** How many pains are in the index under the current profile. */
    public long indexed() {
        var profile = profile();
        if (profile == null) {
            return 0L;
        }
        var n = jdbc.queryForObject("select count(*) from pain_semantic_point where profile = ?", Long.class, profile);
        return n == null ? 0L : n;
    }

    private SemanticPoint point(Due d, float[] vector) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put(SemanticPayload.CANONICAL_OBJECT_ID, d.id().toString());
        payload.put(SemanticPayload.CANONICAL_PUBLIC_ID, d.ref());
        payload.put(SemanticPayload.VERSION, (long) d.version());
        payload.put(SemanticPayload.OBJECT_TYPE, OBJECT_TYPE_PAIN);
        payload.put(SemanticPayload.STATE, d.state());
        payload.put(SemanticPayload.CLASSIFICATION, d.classification());
        payload.put(SemanticPayload.DOMAIN, List.of(d.area()));
        payload.put(SemanticPayload.EMBEDDING_PROFILE, profile());
        return new SemanticPoint(d.id(), vector, java.util.Collections.unmodifiableMap(payload));
    }

    static BigDecimal cosine(double value) {
        return BigDecimal.valueOf(Math.max(-1.0, Math.min(1.0, value))).setScale(4, RoundingMode.HALF_UP);
    }

    private static Classification classificationOf(String value) {
        try {
            return value == null ? null : Classification.valueOf(value);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private record Due(UUID id, String ref, int version, String area, String state, String classification,
                       String statement) {
    }
}
