package com.isc.edrak.standingrule;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIds;
import com.isc.edrak.ingestion.ProposalScreeningService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What the standing rules read and write (V103, V104), and nothing else: the confirmed rule of an area, the areas
 * kept manual, the knowledge a rule is asked about, and the verdicts ({@code SRV-########}). The gate's decisions
 * are made in {@link StandingRuleGate}; this only answers questions of the record, so the conditions can be tested
 * without a database.
 */
@Component
public class StandingRuleVerdicts {

    public static final String PREFIX = "SRV";

    /** A proposed knowledge version, as a rule weighs it. */
    record Candidate(UUID versionId, UUID entryId, String ref, long version, String state, List<String> domains,
                     Classification classification, String title, String contentHash, List<String> concepts) {

        Candidate {
            concepts = concepts == null ? List.of() : List.copyOf(concepts);
        }

        /** A candidate carrying no concept codes. */
        Candidate(UUID versionId, UUID entryId, String ref, long version, String state, List<String> domains,
                  Classification classification, String title, String contentHash) {
            this(versionId, entryId, ref, version, state, domains, classification, title, contentHash, List.of());
        }
    }

    /** The latest verdict of a rule on a version, with what it needs to be reaffirmed in place. */
    record Stored(UUID id, long ruleVersion, RuleEvaluation evaluation) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public StandingRuleVerdicts(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The version, or empty when it does not exist. */
    Optional<Candidate> candidate(String knowledgeRef, long version) {
        return jdbc.query("""
                SELECT kv.id, kv.knowledge_id, e.public_id, kv.version, kv.state, kv.domain_codes, kv.classification,
                       kv.title, kv.content_hash, kv.concept_codes
                FROM knowledge_version kv JOIN knowledge_entry e ON e.id = kv.knowledge_id
                WHERE e.public_id = ? AND kv.version = ?""", (rs, n) -> new Candidate((UUID) rs.getObject(1),
                (UUID) rs.getObject(2), rs.getString(3), rs.getLong(4), rs.getString(5), strings(rs, 6),
                Classification.valueOf(rs.getString(7)), rs.getString(8), rs.getString(9), strings(rs, 10)),
                knowledgeRef, version)
                .stream().findFirst();
    }

    /**
     * The rules that stand for these areas: the CONFIRMED version of each area's rule (V103 allows one per area).
     * The same reading as Track B's {@code StandingRuleRecords.confirmedFor(area).rule()}, field for field, since
     * {@code confirmUnderRule} re-reads the rule and refuses one that differs; queried here directly because that
     * class is not on this branch's base.
     */
    List<StandingRule> confirmedRulesFor(Collection<String> domains) {
        if (domains == null || domains.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                SELECT r.public_id, v.version, v.domain_code, v.min_distinct_people,
                       v.allow_one_person_plus_confirmed_source, v.ceiling, v.daily_cap, v.state, v.proposed_by,
                       v.confirmed_by, v.confirmed_at
                FROM standing_rule_version v JOIN standing_rule r ON r.id = v.rule_id
                WHERE v.state = 'CONFIRMED' AND v.domain_code = ANY(?)
                ORDER BY r.public_id""", (rs, n) -> new StandingRule(rs.getString(1), rs.getLong(2), rs.getString(3),
                rs.getInt(4), rs.getBoolean(5), Classification.valueOf(rs.getString(6)), rs.getInt(7),
                StandingRuleState.valueOf(rs.getString(8)), rs.getString(9), rs.getString(10),
                rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant()),
                (Object) domains.toArray(String[]::new));
    }

    /** Which of these areas are kept manual. */
    Set<String> excludedAmong(Collection<String> domains) {
        if (domains == null || domains.isEmpty()) {
            return Set.of();
        }
        return new LinkedHashSet<>(jdbc.queryForList("SELECT domain_code FROM standing_rule_exclusion "
                + "WHERE domain_code = ANY(?) ORDER BY domain_code", String.class, (Object) domains.toArray(String[]::new)));
    }

    /**
     * What confirmed knowledge says against this version: an open or proposed CONTRADICTS edge touching it, or a
     * confirmed version of other knowledge in one of its areas covering the same ground (the screening's title
     * similarity, at its threshold) with different content. Each in words a person reads; empty when nothing does.
     */
    List<String> contradictionsOf(Candidate c) {
        var found = new ArrayList<String>();
        jdbc.query("""
                SELECT public_id, state FROM knowledge_relationship
                WHERE relationship_type = 'CONTRADICTS' AND state IN ('PROPOSED', 'CONFIRMED')
                  AND (source_object_id IN (?, ?) OR target_object_id IN (?, ?))
                ORDER BY public_id""", rs -> {
            found.add("an " + ("CONFIRMED".equals(rs.getString(2)) ? "open" : "proposed") + " contradiction ("
                    + rs.getString(1) + ") touches it");
        }, c.entryId(), c.versionId(), c.entryId(), c.versionId());
        if (!c.domains().isEmpty()) {
            jdbc.query("""
                    SELECT e.public_id, kv.version, kv.title, kv.content_hash
                    FROM knowledge_version kv JOIN knowledge_entry e ON e.id = kv.knowledge_id
                    WHERE kv.state = 'CONFIRMED' AND kv.domain_codes && ?::text[] AND kv.knowledge_id <> ?
                    ORDER BY e.public_id""", rs -> {
                var similarity = ProposalScreeningService.titleSimilarity(c.title(), rs.getString(3));
                if (similarity >= ProposalScreeningService.CONTRADICTION_THRESHOLD
                        && !rs.getString(4).equals(c.contentHash())) {
                    found.add("it covers the same ground as confirmed %s v%d with different content (similarity %.2f)"
                            .formatted(rs.getString(1), rs.getLong(2), similarity));
                }
            }, c.domains().toArray(String[]::new), c.entryId());
        }
        return found;
    }

    /** The confirmed version of the same entry, if one stands. */
    Optional<Long> incumbent(UUID entryId) {
        return jdbc.queryForList("SELECT version FROM knowledge_version WHERE knowledge_id = ? AND state = 'CONFIRMED'",
                Long.class, entryId).stream().findFirst();
    }

    /**
     * How many distinct knowledge versions the rule has already acted on (or, in dry run, would have) on this UTC
     * day, not counting {@code except}: what its daily cap is measured against.
     */
    int countedOn(String ruleRef, LocalDate day, Collection<RuleVerdict> verdicts, UUID except) {
        var from = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        var n = jdbc.queryForObject("""
                SELECT count(DISTINCT knowledge_version_id) FROM standing_rule_verdict
                WHERE rule_public_id = ? AND verdict = ANY(?) AND evaluated_at >= ? AND evaluated_at < ?
                  AND knowledge_version_id <> ?""", Long.class, ruleRef,
                verdicts.stream().map(Enum::name).toArray(String[]::new), Timestamp.from(from),
                Timestamp.from(from.plusSeconds(86_400)), except);
        return n == null ? 0 : n.intValue();
    }

    /** The latest verdict of this rule on this version, or empty when it never weighed it. */
    Optional<Stored> latest(UUID knowledgeVersionId, String ruleRef) {
        return jdbc.query("SELECT * FROM standing_rule_verdict WHERE knowledge_version_id = ? AND rule_public_id = ? "
                        + "ORDER BY evaluated_at DESC, public_id DESC LIMIT 1", this::row, knowledgeVersionId, ruleRef)
                .stream().findFirst();
    }

    /** The latest verdict on any version of the knowledge, by any rule. */
    public Optional<RuleEvaluation> latestOn(String knowledgeRef) {
        return jdbc.query("SELECT * FROM standing_rule_verdict WHERE knowledge_public_id = ? "
                        + "ORDER BY evaluated_at DESC, public_id DESC LIMIT 1", this::row, knowledgeRef)
                .stream().findFirst().map(Stored::evaluation);
    }

    Stored insert(UUID knowledgeVersionId, RuleEvaluation e, List<String> reasons, Map<String, Object> acted) {
        var n = jdbc.queryForObject("SELECT nextval('standing_rule_verdict_public_id_seq')", Long.class);
        var id = UUID.randomUUID();
        var publicId = PublicIds.format(PREFIX, n);
        var at = Timestamp.from(e.evaluatedAt());
        jdbc.update("""
                INSERT INTO standing_rule_verdict (id, public_id, rule_public_id, rule_version, knowledge_version_id,
                    knowledge_public_id, knowledge_version, verdict, checks, reasons, inputs_hash, evaluated_at,
                    reaffirmed_at, acted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?::jsonb)""", id, publicId, e.ruleRef(),
                e.ruleVersion(), knowledgeVersionId, e.knowledgeRef(), e.knowledgeVersion(), e.verdict().name(),
                json.writeValueAsString(e.checks()), reasons.toArray(String[]::new), e.inputsHash(), at, at,
                json.writeValueAsString(acted == null ? Map.of() : acted));
        return new Stored(id, e.ruleVersion(), new RuleEvaluation(publicId, e.ruleRef(), e.ruleVersion(),
                e.knowledgeRef(), e.knowledgeVersion(), e.verdict(), e.checks(), e.inputsHash(), e.evaluatedAt()));
    }

    void reaffirm(UUID id, Instant at) {
        jdbc.update("UPDATE standing_rule_verdict SET reaffirmed_at = ? WHERE id = ?", Timestamp.from(at), id);
    }

    /**
     * Proposed knowledge with origin null (a person's or an agent's, never an outside agent's suggestion) in an
     * area some confirmed rule covers, the least recently weighed first: what the sweep looks at. Knowledge no rule
     * covers never receives a verdict, so it is left out here rather than holding the front of the queue for ever.
     */
    List<String[]> sweepCandidates(int cap) {
        return jdbc.query("""
                WITH covered AS (SELECT DISTINCT domain_code FROM standing_rule_version WHERE state = 'CONFIRMED')
                SELECT e.public_id, kv.version FROM knowledge_version kv JOIN knowledge_entry e ON e.id = kv.knowledge_id
                WHERE kv.state = 'PROPOSED' AND kv.origin IS NULL
                  AND kv.domain_codes && ARRAY(SELECT domain_code FROM covered)::text[]
                ORDER BY (SELECT max(s.reaffirmed_at) FROM standing_rule_verdict s
                          WHERE s.knowledge_version_id = kv.id) ASC NULLS FIRST, kv.created_at, e.public_id
                LIMIT ?""", (rs, n) -> new String[] {rs.getString(1), Long.toString(rs.getLong(2))}, cap);
    }

    /** Proposed knowledge citing a statement of this sealed conversation ({@code SRC-}): what its seal re-opens. */
    List<String[]> proposedCiting(String artifactRef) {
        return jdbc.query("""
                SELECT DISTINCT e.public_id, kv.version FROM object_source_ref r
                JOIN source_fragment f ON f.id = r.source_fragment_id
                JOIN source_artifact a ON a.id = f.source_artifact_id
                JOIN knowledge_version kv ON kv.id = r.object_id
                JOIN knowledge_entry e ON e.id = kv.knowledge_id
                WHERE r.object_type = 'KNOWLEDGE_VERSION' AND a.public_id = ? AND kv.state = 'PROPOSED'
                ORDER BY e.public_id""", (rs, n) -> new String[] {rs.getString(1), Long.toString(rs.getLong(2))},
                artifactRef);
    }

    private Stored row(ResultSet rs, int n) throws SQLException {
        var evaluation = new RuleEvaluation(rs.getString("public_id"), rs.getString("rule_public_id"),
                rs.getLong("rule_version"), rs.getString("knowledge_public_id"), rs.getLong("knowledge_version"),
                RuleVerdict.valueOf(rs.getString("verdict")),
                json.readValue(rs.getString("checks"), new TypeReference<List<RuleCheck>>() { }),
                rs.getString("inputs_hash"), rs.getTimestamp("evaluated_at").toInstant());
        return new Stored((UUID) rs.getObject("id"), rs.getLong("rule_version"), evaluation);
    }

    private static List<String> strings(ResultSet rs, int column) throws SQLException {
        var array = rs.getArray(column);
        return array == null ? List.of() : Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
