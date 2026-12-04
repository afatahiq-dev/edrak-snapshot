package com.isc.edrak.standingrule;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIds;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Standing rules, the areas kept manual and the verdicts on the record (V103, ADR-075). Depends on nothing but the
 * database, so the knowledge lifecycle can re-read a rule at the moment it confirms under it without depending on
 * the service that governs the rule.
 */
@Component
public class StandingRuleRecords {

    public static final String RULE_PREFIX = "RUL";
    public static final String VERDICT_PREFIX = "SRV";

    /** One version of a rule as it stands, with what a person reviewing it needs beside the contract's fields. */
    public record RuleView(String ref, long version, String domainCode, int minDistinctPeople,
                           boolean allowOnePersonPlusConfirmedSource, Classification ceiling, int dailyCap,
                           StandingRuleState state, String note, String proposedBy, Instant proposedAt,
                           String confirmedBy, String confirmedByFunction, Instant confirmedAt, String suspendedBy,
                           Instant suspendedAt, String retiredBy, Instant retiredAt, String decisionReason) {

        public StandingRule rule() {
            return new StandingRule(ref, version, domainCode, minDistinctPeople, allowOnePersonPlusConfirmedSource,
                    ceiling, dailyCap, state, proposedBy, confirmedBy, confirmedAt);
        }

        /** The form a validation record and a reason name it by: {@code RUL-00000001 v2}. */
        public String citation() {
            return ref + " v" + version;
        }
    }

    /** A stored version with its technical keys, for the service. */
    record Stored(UUID ruleId, UUID versionId, RuleView view) {
    }

    public record Exclusion(String domainCode, String reason, String addedBy, Instant addedAt) {
    }

    /**
     * One verdict, the contract's {@link RuleEvaluation} fields first, then what a person reading it needs: the
     * reasons in words, when it was last reaffirmed, what was done, the rule's area, the knowledge's title, areas
     * and state, and, once a person undid it, who, when and why (also under {@code acted.undone}).
     */
    public record VerdictView(String verdictRef, String ruleRef, long ruleVersion, String knowledgeRef,
                              long knowledgeVersion, RuleVerdict verdict, List<RuleCheck> checks, String inputsHash,
                              Instant evaluatedAt, List<String> reasons, Instant reaffirmedAt, Map<String, Object> acted,
                              String domainCode, String knowledgeTitle, List<String> knowledgeDomains,
                              String knowledgeState, Classification classification, String undoneBy, Instant undoneAt,
                              String undoReason) {
    }

    /** A verdict with its technical key, for the undo. */
    record StoredVerdict(UUID id, VerdictView view) {
    }

    private static final String RULE_SELECT = """
            SELECT r.id AS rule_id, r.public_id, v.* FROM standing_rule_version v
            JOIN standing_rule r ON r.id = v.rule_id
            """;

    private static final String VERDICT_SELECT = """
            SELECT s.*, k.title AS knowledge_title, k.domain_codes AS knowledge_domains, k.state AS knowledge_state,
                   k.classification AS knowledge_classification, rv.domain_code AS rule_domain_code
            FROM standing_rule_verdict s JOIN knowledge_version k ON k.id = s.knowledge_version_id
            LEFT JOIN standing_rule r ON r.public_id = s.rule_public_id
            LEFT JOIN standing_rule_version rv ON rv.rule_id = r.id AND rv.version = s.rule_version
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public StandingRuleRecords(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ------------------------------------------------------------------ rules

    /** Every version of every rule, newest rule first and its versions in order. */
    public List<RuleView> all() {
        return jdbc.query(RULE_SELECT + " ORDER BY r.public_id DESC, v.version", this::rule).stream()
                .map(Stored::view).toList();
    }

    public Optional<RuleView> find(String ref, long version) {
        return jdbc.query(RULE_SELECT + " WHERE r.public_id = ? AND v.version = ?", this::rule, ref, version).stream()
                .findFirst().map(Stored::view);
    }

    /** Every version of one rule, in order. */
    public List<RuleView> history(String ref) {
        return jdbc.query(RULE_SELECT + " WHERE r.public_id = ? ORDER BY v.version", this::rule, ref).stream()
                .map(Stored::view).toList();
    }

    /** The confirmed rule for an area, if one is: the only rule that ever applies there. */
    public Optional<RuleView> confirmedFor(String domainCode) {
        return jdbc.query(RULE_SELECT + " WHERE v.domain_code = ? AND v.state = 'CONFIRMED'", this::rule, domainCode)
                .stream().findFirst().map(Stored::view);
    }

    Optional<Stored> stored(String ref, long version) {
        return jdbc.query(RULE_SELECT + " WHERE r.public_id = ? AND v.version = ? FOR UPDATE OF v", this::rule, ref,
                version).stream().findFirst();
    }

    /** The versions of an area's rules that are live (proposed, confirmed or suspended), locked. */
    List<Stored> liveIn(String domainCode) {
        return jdbc.query(RULE_SELECT + " WHERE v.domain_code = ? AND v.state <> 'RETIRED' ORDER BY v.version "
                + "FOR UPDATE OF v", this::rule, domainCode);
    }

    /** The rule identity that holds an area: the one whose versions name it, the most recent if several did. */
    Optional<UUID> ruleIdFor(String domainCode) {
        return jdbc.queryForList("""
                SELECT r.id FROM standing_rule r JOIN standing_rule_version v ON v.rule_id = r.id
                WHERE v.domain_code = ? GROUP BY r.id ORDER BY max(v.proposed_at) DESC LIMIT 1""",
                UUID.class, domainCode).stream().findFirst();
    }

    String publicIdOf(UUID ruleId) {
        return jdbc.queryForObject("SELECT public_id FROM standing_rule WHERE id = ?", String.class, ruleId);
    }

    long highestVersion(UUID ruleId) {
        var highest = jdbc.queryForObject("SELECT max(version) FROM standing_rule_version WHERE rule_id = ?",
                Long.class, ruleId);
        return highest == null ? 0 : highest;
    }

    UUID insertRule(String createdBy, Instant at) {
        var n = jdbc.queryForObject("SELECT nextval('standing_rule_public_id_seq')", Long.class);
        var id = UUID.randomUUID();
        jdbc.update("INSERT INTO standing_rule (id, public_id, created_by, created_at) VALUES (?, ?, ?, ?)", id,
                PublicIds.format(RULE_PREFIX, n), createdBy, Timestamp.from(at));
        return id;
    }

    UUID insertVersion(UUID ruleId, long version, String domainCode, int minDistinctPeople, boolean onePlusSource,
                       Classification ceiling, int dailyCap, String note, String proposedBy, Instant at) {
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO standing_rule_version (id, rule_id, version, domain_code, min_distinct_people,
                    allow_one_person_plus_confirmed_source, ceiling, daily_cap, state, note, proposed_by, proposed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PROPOSED', ?, ?, ?)""",
                id, ruleId, version, domainCode, minDistinctPeople, onePlusSource, ceiling.name(), dailyCap, note,
                proposedBy, Timestamp.from(at));
        return id;
    }

    void markConfirmed(UUID versionId, String by, String function, String reason, Instant at) {
        jdbc.update("""
                UPDATE standing_rule_version SET state = 'CONFIRMED', confirmed_by = ?, confirmed_by_function = ?,
                    confirmed_at = ?, decision_reason = ? WHERE id = ?""",
                by, function, Timestamp.from(at), reason, versionId);
    }

    void markSuspended(UUID versionId, String by, String reason, Instant at) {
        jdbc.update("UPDATE standing_rule_version SET state = 'SUSPENDED', suspended_by = ?, suspended_at = ?, "
                + "decision_reason = ? WHERE id = ?", by, Timestamp.from(at), reason, versionId);
    }

    void markRetired(UUID versionId, String by, String reason, Instant at) {
        jdbc.update("UPDATE standing_rule_version SET state = 'RETIRED', retired_by = ?, retired_at = ?, "
                + "decision_reason = ? WHERE id = ?", by, Timestamp.from(at), reason, versionId);
    }

    // ------------------------------------------------------------- exclusions

    public List<Exclusion> exclusions() {
        return jdbc.query("SELECT * FROM standing_rule_exclusion ORDER BY domain_code", (rs, n) -> new Exclusion(
                rs.getString("domain_code"), rs.getString("reason"), rs.getString("added_by"),
                rs.getTimestamp("added_at").toInstant()));
    }

    /** Whether an area is kept manual: no rule covers it, whatever is proposed or confirmed. */
    public boolean excluded(String domainCode) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM standing_rule_exclusion WHERE domain_code = ?)", Boolean.class,
                domainCode));
    }

    boolean addExclusion(String domainCode, String reason, String by, Instant at) {
        return jdbc.update("INSERT INTO standing_rule_exclusion (domain_code, reason, added_by, added_at) "
                + "VALUES (?, ?, ?, ?) ON CONFLICT (domain_code) DO NOTHING", domainCode, reason, by,
                Timestamp.from(at)) == 1;
    }

    Optional<Exclusion> removeExclusion(String domainCode) {
        return jdbc.query("DELETE FROM standing_rule_exclusion WHERE domain_code = ? RETURNING *", (rs, n) ->
                new Exclusion(rs.getString("domain_code"), rs.getString("reason"), rs.getString("added_by"),
                        rs.getTimestamp("added_at").toInstant()), domainCode).stream().findFirst();
    }

    // --------------------------------------------------------------- verdicts

    /**
     * Verdicts, newest first, filtered by any of rule, verdict and day (UTC, on when it was evaluated).
     *
     * @param limit at most this many
     */
    public List<VerdictView> verdicts(String ruleRef, RuleVerdict verdict, LocalDate day, int limit) {
        var where = new ArrayList<String>();
        var args = new ArrayList<Object>();
        if (ruleRef != null && !ruleRef.isBlank()) {
            where.add("s.rule_public_id = ?");
            args.add(ruleRef.trim());
        }
        if (verdict != null) {
            where.add("s.verdict = ?");
            args.add(verdict.name());
        }
        if (day != null) {
            where.add("s.evaluated_at >= ? AND s.evaluated_at < ?");
            args.add(Timestamp.from(day.atStartOfDay(ZoneOffset.UTC).toInstant()));
            args.add(Timestamp.from(day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()));
        }
        args.add(limit);
        return jdbc.query(VERDICT_SELECT + (where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where))
                + " ORDER BY s.evaluated_at DESC, s.public_id DESC LIMIT ?", this::verdictRow, args.toArray()).stream()
                .map(StoredVerdict::view).toList();
    }

    public Optional<VerdictView> verdict(String verdictRef) {
        return jdbc.query(VERDICT_SELECT + " WHERE s.public_id = ?", this::verdictRow, verdictRef).stream().findFirst()
                .map(StoredVerdict::view);
    }

    Optional<StoredVerdict> lockVerdict(String verdictRef) {
        return jdbc.query(VERDICT_SELECT + " WHERE s.public_id = ? FOR UPDATE OF s", this::verdictRow, verdictRef)
                .stream().findFirst();
    }

    void markUndone(UUID verdictId, Map<String, Object> acted) {
        jdbc.update("UPDATE standing_rule_verdict SET verdict = 'UNDONE', acted = ?::jsonb WHERE id = ?",
                json.writeValueAsString(acted), verdictId);
    }

    // ------------------------------------------------------------------ rows

    private Stored rule(ResultSet rs, int n) throws SQLException {
        var view = new RuleView(rs.getString("public_id"), rs.getLong("version"), rs.getString("domain_code"),
                rs.getInt("min_distinct_people"), rs.getBoolean("allow_one_person_plus_confirmed_source"),
                Classification.valueOf(rs.getString("ceiling")), rs.getInt("daily_cap"),
                StandingRuleState.valueOf(rs.getString("state")), rs.getString("note"), rs.getString("proposed_by"),
                instant(rs, "proposed_at"), rs.getString("confirmed_by"), rs.getString("confirmed_by_function"),
                instant(rs, "confirmed_at"), rs.getString("suspended_by"), instant(rs, "suspended_at"),
                rs.getString("retired_by"), instant(rs, "retired_at"), rs.getString("decision_reason"));
        return new Stored((UUID) rs.getObject("rule_id"), (UUID) rs.getObject("id"), view);
    }

    private StoredVerdict verdictRow(ResultSet rs, int n) throws SQLException {
        Map<String, Object> acted = json.readValue(rs.getString("acted"), new TypeReference<Map<String, Object>>() { });
        var undone = acted.get("undone") instanceof Map<?, ?> u ? u : null;
        var view = new VerdictView(rs.getString("public_id"), rs.getString("rule_public_id"), rs.getLong("rule_version"),
                rs.getString("knowledge_public_id"), rs.getLong("knowledge_version"),
                RuleVerdict.valueOf(rs.getString("verdict")),
                json.readValue(rs.getString("checks"), new TypeReference<List<RuleCheck>>() { }),
                rs.getString("inputs_hash"), instant(rs, "evaluated_at"), strings(rs, "reasons"),
                instant(rs, "reaffirmed_at"),
                acted, rs.getString("rule_domain_code"), rs.getString("knowledge_title"),
                strings(rs, "knowledge_domains"), rs.getString("knowledge_state"),
                Classification.valueOf(rs.getString("knowledge_classification")),
                undone == null ? null : (String) undone.get("by"),
                undone == null || undone.get("at") == null ? null : Instant.parse(String.valueOf(undone.get("at"))),
                undone == null ? null : (String) undone.get("reason"));
        return new StoredVerdict((UUID) rs.getObject("id"), view);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }

    private static List<String> strings(ResultSet rs, String column) throws SQLException {
        var array = rs.getArray(column);
        return array == null ? List.of() : Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
