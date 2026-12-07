package com.isc.edrak.pain.association;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.semantic.EmbeddingModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Proposes associations between a pain version and the pains on the record (V176), and reads them back.
 *
 * <p>For one pain version: the candidates are the live pains (newest version, not archived, not merged, PROPOSED or
 * CONFIRMED) of the same area, plus those of any area that share a persona, an experience or a transaction pattern
 * with it, or that Helix's words about it already name. A lexical prefilter keeps at most
 * {@code edrak.pain.association.candidates} of them (every structural sharer first), which bounds the embedding calls
 * when the semantic signal is on. Each is scored by {@link PainAssociationScorer}; at most
 * {@code edrak.pain.association.keep} with a kind are written PROPOSED.
 *
 * <p>Never: a merge, a change to any pain or version, an embedding stored or indexed, a projection (ruling M(c)), a
 * CONFIRMED row. Off unless {@code edrak.pain.association.enabled}.
 */
@Service
public class PainAssociations {

    private static final Logger log = LoggerFactory.getLogger(PainAssociations.class);

    public static final String ACTION_READ = "PAIN_ASSOCIATIONS_READ";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final PainAssociationProperties properties;
    private final ObjectProvider<EmbeddingModel> embeddings;
    private final ObjectProvider<PainRegister> register;
    private final ObjectProvider<AuditService> audit;
    private final ObjectMapper json;
    private final Clock clock;

    private com.isc.edrak.semantic.ProjectionCeiling ceiling;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCeiling(com.isc.edrak.semantic.ProjectionCeiling ceiling) {
        this.ceiling = ceiling;
    }

    public PainAssociations(JdbcTemplate jdbc, PainAssociationProperties properties,
                            ObjectProvider<EmbeddingModel> embeddings, ObjectProvider<PainRegister> register,
                            ObjectProvider<AuditService> audit, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.properties = properties == null ? PainAssociationProperties.defaults() : properties;
        this.embeddings = embeddings;
        this.register = register;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    public boolean enabled() {
        return properties.enabled();
    }

    /** One association written (or already on the record). */
    public record Written(String sourceRef, long sourceVersion, String targetRef, long targetVersion,
                          PainAssociationKind kind, double score, String method, String basis) {
    }

    /**
     * Scores the pain version against its candidates and writes the PROPOSED associations. Does nothing when the
     * switch is off or the version is not on the record.
     */
    @Transactional
    public List<Written> associate(String painRef, long version) {
        if (!properties.enabled() || painRef == null) {
            return List.of();
        }
        var source = sourceFacts(painRef, version);
        if (source.isEmpty()) {
            return List.of();
        }
        var assessed = assess(source.get());
        var out = new ArrayList<Written>();
        var now = Timestamp.from(clock.instant());
        for (var a : assessed) {
            out.add(write(source.get(), a.candidate(), a.assessment(), now));
        }
        return out;
    }

    /** A candidate and how it was assessed against the source. */
    public record Assessed(PainFacts candidate, PainAssociationScorer.Assessment assessment) {
    }

    /** The candidates of the source with a kind, best first, at most {@code keep}. Writes nothing. */
    public List<Assessed> assess(PainFacts source) {
        var candidates = prefilter(source, candidates(source));
        Map<String, Double> semantic = semantic(source, candidates);
        return rank(source, candidates, semantic, properties);
    }

    /** Scores and ranks; the pure part of {@link #assess}, shared with the evaluation. */
    public static List<Assessed> rank(PainFacts source, Collection<PainFacts> candidates,
                                      Map<String, Double> semantic, PainAssociationProperties settings) {
        return candidates.stream()
                .filter(c -> !c.ref().equals(source.ref()))
                .map(c -> new Assessed(c, PainAssociationScorer.assess(source, c,
                        semantic == null ? null : semantic.get(c.ref()), settings)))
                .filter(a -> a.assessment().kind() != null)
                // Corroborated kinds first, then by score: words alone never crowd out a pain linked by Helix's
                // alternative, by shared structure or by a corroborated same core (found in the full suite, where
                // many near-identical statements in one area outscored the pain sharing the experience).
                .sorted(Comparator.comparingInt((Assessed a) -> strength(a.assessment().kind()))
                        .thenComparingDouble(a -> -a.assessment().score())
                        .thenComparing(a -> a.candidate().ref()))
                .limit(settings.keep())
                .toList();
    }

    /** How much evidence a kind stands on: lower first. Text alone comes last. */
    static int strength(PainAssociationKind kind) {
        return switch (kind) {
            case CAUSALLY_RELATED, MAY_BE_SYMPTOM_OF -> 0;
            case POSSIBLE_SAME_CORE_PAIN -> 1;
            case STRUCTURALLY_SIMILAR -> 2;
            case SEMANTICALLY_RELATED -> 3;
        };
    }

    /**
     * The lexical prefilter: every candidate sharing an experience, a pattern or named by Helix is kept; the rest by
     * lexical similarity (statement, and Helix's words about the source) until {@code candidates}.
     */
    List<PainFacts> prefilter(PainFacts source, List<PainFacts> all) {
        var named = new HashSet<String>();
        source.helix().forEach(h -> {
            if (h.relatedPainRef() != null) {
                named.add(h.relatedPainRef());
            }
        });
        var kept = new ArrayList<PainFacts>();
        var rest = new ArrayList<Map.Entry<PainFacts, Double>>();
        for (var c : all) {
            if (named.contains(c.ref()) || shares(source.experiences(), c.experiences())
                    || shares(source.patterns(), c.patterns())) {
                kept.add(c);
            } else {
                var best = PainAssociationScorer.lexical(source.statement(), c.statement());
                for (var h : source.helix()) {
                    best = Math.max(best, PainAssociationScorer.lexical(h.text(), c.statement()));
                }
                rest.add(Map.entry(c, best));
            }
        }
        rest.sort(Comparator.comparingDouble((Map.Entry<PainFacts, Double> e) -> -e.getValue()));
        for (var e : rest) {
            if (kept.size() >= properties.candidates()) {
                break;
            }
            kept.add(e.getKey());
        }
        return kept.size() > properties.candidates() ? kept.subList(0, properties.candidates()) : kept;
    }

    /**
     * Embedding cosine of the source against each candidate, in memory, when the semantic switch is on (ruling M(c):
     * off until the owner lifts it). Null when off or no model is configured; nothing is stored.
     */
    private Map<String, Double> semantic(PainFacts source, List<PainFacts> candidates) {
        if (!properties.semantic().enabled() || candidates.isEmpty()) {
            return null;
        }
        var model = embeddings == null ? null : embeddings.getIfAvailable();
        if (model == null) {
            return null;
        }
        // C-10: a statement above the projection ceiling is not sent to an outside embedder: the source then has no
        // semantic signal at all, and a candidate above it is scored without one.
        var ceiling = this.ceiling == null ? new com.isc.edrak.semantic.ProjectionCeiling(null) : this.ceiling;
        if (!ceiling.admits(model.profile(), source.classification())) {
            return null;
        }
        var admitted = candidates.stream().filter(c -> ceiling.admits(model.profile(), c.classification())).toList();
        if (admitted.isEmpty()) {
            return null;
        }
        try {
            return cosines(model, source, admitted);
        } catch (RuntimeException failure) {
            log.warn("{}: the semantic signal was not computed ({}); scored without it.", source.ref(),
                    failure.getMessage());
            return null;
        }
    }

    /** The cosines of the source's statement against each candidate's; vectors are discarded. */
    public static Map<String, Double> cosines(EmbeddingModel model, PainFacts source, List<PainFacts> candidates) {
        var texts = new ArrayList<String>();
        texts.add(source.statement());
        candidates.forEach(c -> texts.add(c.statement()));
        var vectors = model.embedDocuments(texts);
        var out = new HashMap<String, Double>();
        for (var i = 0; i < candidates.size(); i++) {
            out.put(candidates.get(i).ref(), PainAssociationScorer.cosine(vectors.getFirst(), vectors.get(i + 1)));
        }
        return out;
    }

    /**
     * Writes one association PROPOSED, unless it is already on the record: the same versions, kind and method in the
     * same direction (V176), or, for a symmetric kind, the other way round (V177; both pains of a pair in a pilot's
     * scope would otherwise write it twice).
     */
    private Written write(PainFacts source, PainFacts candidate, PainAssociationScorer.Assessment a, Timestamp now) {
        var from = a.reversed() ? candidate : source;
        var to = a.reversed() ? source : candidate;
        jdbc.update("""
                insert into pain_association (id, source_pain_ref, source_pain_version, target_pain_ref,
                    target_pain_version, kind, score, signals, evidence, method, basis, state, created_at)
                values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), ?, ?, 'PROPOSED', ?)
                on conflict do nothing""",
                UUID.randomUUID(), from.ref(), from.version(), to.ref(), to.version(), a.kind().name(),
                java.math.BigDecimal.valueOf(Math.min(1.0, Math.max(0.0, a.score()))),
                toJson(a.signals()), toJson(Map.of("refs", a.evidence())), a.method(), a.basis(), now);
        return new Written(from.ref(), from.version(), to.ref(), to.version(), a.kind(), a.score(), a.method(),
                a.basis());
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- reading the record ----------------------------------------------------------

    private static final String LIVE = """
            select p.public_id, v.version, v.statement, v.statement_language, v.area_code, v.persona_codes,
                   v.classification
            from pain p
            join pain_version v on v.pain_id = p.id
             and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
            where p.archived_at is null and p.merged_into is null and v.state in ('PROPOSED', 'CONFIRMED')
            """;

    /** The pain version as recorded, with its experiences, patterns and Helix's words. */
    public Optional<PainFacts> sourceFacts(String painRef, long version) {
        var rows = jdbc.query("""
                select p.public_id, v.version, v.statement, v.statement_language, v.area_code, v.persona_codes,
                       v.classification
                from pain p join pain_version v on v.pain_id = p.id
                where p.public_id = ? and v.version = ? and p.merged_into is null""",
                PainAssociations::bare, painRef, version);
        return rows.isEmpty() ? Optional.empty() : Optional.of(enrich(rows).getFirst());
    }

    /** Live pains of the same area, and of any area that share a persona, experience or pattern or Helix named. */
    List<PainFacts> candidates(PainFacts source) {
        var params = new MapSqlParameterSource()
                .addValue("ref", source.ref())
                .addValue("area", source.areaCode())
                .addValue("personas", source.personas().isEmpty() ? List.of("") : List.copyOf(source.personas()))
                .addValue("experiences", source.experiences().isEmpty() ? List.of("")
                        : List.copyOf(source.experiences()))
                .addValue("named", namedBy(source))
                .addValue("ceiling", properties.candidates() * 20);
        var rows = named.query(LIVE + """
                  and p.public_id <> :ref
                  and (v.area_code = :area
                       or p.public_id in (:named)
                       or exists (select 1 from unnest(v.persona_codes) c(code)
                                  where lower(c.code) in (:personas))
                       or exists (select 1 from pain_relationship pr join experience e on e.id = pr.experience_id
                                  where pr.pain_id = p.id and pr.state in ('PROPOSED', 'CONFIRMED')
                                    and e.public_id in (:experiences))
                       or exists (select 1 from pain_relationship pr join experience e on e.id = pr.experience_id
                                  join transaction_pattern_version tv on e.public_id = any(tv.experience_refs)
                                  join transaction_pattern tp on tp.id = tv.pattern_id and tp.archived_at is null
                                  join transaction_pattern_version mine on mine.pattern_id = tp.id
                                  where pr.pain_id = p.id and pr.state in ('PROPOSED', 'CONFIRMED')
                                    and tv.state in ('PROPOSED', 'CONFIRMED')
                                    and mine.state in ('PROPOSED', 'CONFIRMED')
                                    and exists (select 1 from unnest(mine.experience_refs) m(ref)
                                                where m.ref in (:experiences))))
                order by (v.area_code = :area) desc, p.public_id
                limit :ceiling""", params, (rs, i) -> bare(rs, i));
        return enrich(rows);
    }

    private static List<String> namedBy(PainFacts source) {
        var out = new ArrayList<String>();
        for (var h : source.helix()) {
            if (h.relatedPainRef() != null) {
                out.add(h.relatedPainRef());
            }
        }
        return out.isEmpty() ? List.of("") : out;
    }

    private static PainFacts bare(ResultSet rs, int i) throws SQLException {
        var personas = new HashSet<String>();
        Array array = rs.getArray("persona_codes");
        if (array != null) {
            for (var o : (Object[]) array.getArray()) {
                if (o != null && !o.toString().isBlank()) {
                    personas.add(o.toString().strip().toLowerCase(Locale.ROOT));
                }
            }
        }
        return new PainFacts(rs.getString("public_id"), rs.getLong("version"), rs.getString("statement"),
                rs.getString("statement_language"), rs.getString("area_code"), personas,
                Classification.valueOf(rs.getString("classification")), Set.of(), Set.of(), List.of());
    }

    /** Adds experiences, patterns and Helix's words, in three queries for the whole batch. */
    private List<PainFacts> enrich(List<PainFacts> bare) {
        if (bare.isEmpty()) {
            return bare;
        }
        var refs = bare.stream().map(PainFacts::ref).distinct().toList();
        var experiences = new HashMap<String, Set<String>>();
        named.query("""
                select p.public_id as pain, e.public_id as experience
                from pain_relationship pr join pain p on p.id = pr.pain_id join experience e on e.id = pr.experience_id
                where p.public_id in (:refs) and pr.state in ('PROPOSED', 'CONFIRMED')""",
                Map.of("refs", refs), rs -> {
                    experiences.computeIfAbsent(rs.getString("pain"), k -> new HashSet<>())
                            .add(rs.getString("experience"));
                });
        var allExperiences = experiences.values().stream().flatMap(Set::stream).distinct().toList();
        var patternsOf = new HashMap<String, Set<String>>();
        if (!allExperiences.isEmpty()) {
            named.query("""
                    select x.ref as experience, tp.public_id as pattern
                    from transaction_pattern tp
                    join transaction_pattern_version tv on tv.pattern_id = tp.id
                     and tv.version = (select max(y.version) from transaction_pattern_version y
                                       where y.pattern_id = tp.id)
                    cross join lateral unnest(tv.experience_refs) as x(ref)
                    where tp.archived_at is null and tv.state in ('PROPOSED', 'CONFIRMED')
                      and x.ref in (:experiences)""",
                    Map.of("experiences", allExperiences), rs -> {
                        patternsOf.computeIfAbsent(rs.getString("experience"), k -> new HashSet<>())
                                .add(rs.getString("pattern"));
                    });
        }
        var helix = new HashMap<String, List<PainFacts.HelixWords>>();
        named.query("""
                select pain_ref, kind, related_text, related_pain_ref, source_ref, suggestion_ref
                from pain_relation where pain_ref in (:refs) order by created_at, related_text""",
                Map.of("refs", refs), rs -> {
                    helix.computeIfAbsent(rs.getString("pain_ref"), k -> new ArrayList<>())
                            .add(new PainFacts.HelixWords(rs.getString("kind"), rs.getString("related_text"),
                                    rs.getString("related_pain_ref"), rs.getString("source_ref"),
                                    rs.getString("suggestion_ref")));
                });
        var out = new ArrayList<PainFacts>();
        for (var p : bare) {
            var exps = experiences.getOrDefault(p.ref(), Set.of());
            var patterns = new HashSet<String>();
            exps.forEach(e -> patterns.addAll(patternsOf.getOrDefault(e, Set.of())));
            out.add(new PainFacts(p.ref(), p.version(), p.statement(), p.language(), p.areaCode(), p.personas(),
                    p.classification(), exps, patterns, helix.getOrDefault(p.ref(), List.of())));
        }
        return out;
    }

    private static boolean shares(Set<String> a, Set<String> b) {
        for (var x : a) {
            if (b.contains(x)) {
                return true;
            }
        }
        return false;
    }

    // ---- the read -------------------------------------------------------------------

    /** One association as a person reads it: the other pain, its kind, and what it stands on. */
    public record Association(String direction, String painRef, long painVersion, String otherPainRef,
                              long otherPainVersion, String otherStatement, String otherArea, String kind,
                              double score, Map<String, Object> signals, List<String> evidence, String method,
                              String basis, String state, Instant createdAt) {
    }

    /**
     * The associations of a pain (as source or target), for a person. The pain must be visible to the caller (404
     * otherwise, by the register's rule); an association whose other pain's newest version is above the caller's
     * clearance is left out. Agents are refused.
     */
    @Transactional(readOnly = true)
    public List<Association> of(String painRef, CallerIdentity caller) {
        if (caller.isAgent()) {
            throw new RefusedException("PAIN_ASSOCIATIONS_ARE_FOR_PEOPLE", 403,
                    "Pain associations are proposals for a person reviewing pains, not for an agent.",
                    "Read the pain itself; it carries what an agent is given.");
        }
        var pain = register.getObject().require(painRef, caller);
        var ref = pain.getPain().getPublicId();
        var rows = jdbc.query("""
                select a.*, case when a.source_pain_ref = ? then 'OUT' else 'IN' end as direction,
                       ov.statement as other_statement, ov.area_code as other_area,
                       ov.classification as other_classification
                from pain_association a
                join pain op on op.public_id = case when a.source_pain_ref = ? then a.target_pain_ref
                                                    else a.source_pain_ref end
                join pain_version ov on ov.pain_id = op.id
                 and ov.version = (select max(x.version) from pain_version x where x.pain_id = op.id)
                where a.source_pain_ref = ? or a.target_pain_ref = ?
                order by a.score desc, a.created_at""", (rs, i) -> {
            if (!caller.mayRead(Classification.valueOf(rs.getString("other_classification")))) {
                return null;
            }
            var out = "OUT".equals(rs.getString("direction"));
            return new Association(rs.getString("direction"),
                    ref, out ? rs.getLong("source_pain_version") : rs.getLong("target_pain_version"),
                    out ? rs.getString("target_pain_ref") : rs.getString("source_pain_ref"),
                    out ? rs.getLong("target_pain_version") : rs.getLong("source_pain_version"),
                    rs.getString("other_statement"), rs.getString("other_area"), rs.getString("kind"),
                    rs.getBigDecimal("score").doubleValue(), readMap(rs.getString("signals")),
                    readRefs(rs.getString("evidence")), rs.getString("method"), rs.getString("basis"),
                    rs.getString("state"), rs.getTimestamp("created_at").toInstant());
        }, ref, ref, ref, ref).stream().filter(java.util.Objects::nonNull).toList();
        var auditor = audit == null ? null : audit.getIfAvailable();
        if (auditor != null) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("associations", rows.size());
            auditor.recordRead(caller, ACTION_READ, PainRegister.OBJECT_PAIN_VERSION, pain.getId(), ref,
                    pain.getVersion(), detail);
        }
        return rows;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String text) {
        try {
            return text == null ? Map.of() : json.readValue(text, LinkedHashMap.class);
        } catch (JacksonException e) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> readRefs(String text) {
        var map = readMap(text);
        return map.get("refs") instanceof List<?> l ? (List<String>) l : List.of();
    }
}
