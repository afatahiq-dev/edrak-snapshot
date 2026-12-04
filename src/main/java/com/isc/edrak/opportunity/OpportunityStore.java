package com.isc.edrak.opportunity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The opportunity register (V077, V080): one row per opportunity, with its
 * lifecycle and the wire shape of BAIP-001 §12A.2 as it was last evaluated,
 * and its versions, each an immutable snapshot of that shape under the
 * governed lifecycle (D-9, decided by Architecture on 14 October 2026;
 * ADR-059).
 *
 * <p>A version's shape and content hash are computed by PostgreSQL from the
 * row, with the very expression V080 used for the rows it migrated
 * ({@link #SHAPE}), so an unchanged evaluation hashes the same and cuts no
 * version, whether the row was written before the ruling or after.
 */
@Component
public class OpportunityStore {

    public static final String PREFIX = com.isc.edrak.common.PublicIds.OPPORTUNITY_PREFIX;

    /**
     * The wire shape a version snapshots, as SQL over the row {@code o}. V080
     * holds the same expression; change one, change both.
     */
    static final String SHAPE = """
            jsonb_build_object(
                'experience', o.experience_public_id,
                'experienceVersion', o.experience_version,
                'foldedExperiences', to_jsonb(o.folded_experiences),
                'domain', o.domain_code,
                'areas', to_jsonb(o.areas),
                'crossDomain', o.cross_domain,
                'component', o.component,
                'pain', o.pain,
                'challenges', o.challenges,
                'demand', o.demand,
                'completeness', o.completeness,
                'outsideSuggestions', to_jsonb(o.outside_suggestions),
                'sessions', to_jsonb(o.sessions),
                'objectives', to_jsonb(o.objectives),
                'capturedBy', o.captured_by)""";

    /** One version as stored. Timestamps are ISO strings or null. */
    public record Version(UUID id, UUID opportunityId, long version, String state, long experienceVersion,
                          Map<String, Object> shape, String contentHash, Long supersedesVersion, String proposedBy,
                          String proposedAt, String validatedBy, String validatedAt, String rejectionReason) {
    }

    /** One opportunity as stored. Timestamps are ISO strings or null. */
    public record Row(UUID id, String publicId, OpportunityState state, UUID experienceId, String experiencePublicId,
                      long experienceVersion, List<String> foldedExperiences, String domainCode, List<String> areas,
                      boolean crossDomain, String crossDomainScope, String component, Map<String, Object> pain,
                      List<Map<String, Object>> challenges, Map<String, Object> demand,
                      Map<String, Object> completeness, Map<String, Object> rule, List<String> outsideSuggestions,
                      List<String> sessions, List<String> objectives, String capturedBy, String createdAt,
                      String updatedAt, String qualifiedBy, String qualifiedFunction, String qualifiedAt,
                      String qualifyNote, String addressedTo, List<String> deliveredSessions, String offeredAt,
                      String acknowledgedBy, String acknowledgedAt, Map<String, Object> takeUp, String takenUpAt,
                      String declinedBy, String declinedAt, String declineReason, String withdrawnBy,
                      String withdrawnAt, String withdrawReason, String buildRequest, String buildRequestedAt,
                      String builtBy, String builtAt, String builtNote, Map<String, Object> told,
                      long recordVersion) {

        /** Every experience this opportunity's demand rests on: its own and those folded into it. */
        public List<String> experiences() {
            var all = new java.util.ArrayList<String>();
            all.add(experiencePublicId);
            foldedExperiences.stream().filter(f -> !all.contains(f)).forEach(all::add);
            return all;
        }
    }

    /** What an evaluation writes: the wire shape as the record now shows it. */
    public record Shape(long experienceVersion, List<String> foldedExperiences, String domainCode, List<String> areas,
                        boolean crossDomain, String component, Map<String, Object> pain,
                        List<Map<String, Object>> challenges, Map<String, Object> demand,
                        Map<String, Object> completeness, Map<String, Object> rule, List<String> outsideSuggestions,
                        List<String> sessions, List<String> objectives, String capturedBy) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public OpportunityStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Row create(UUID experienceId, String experiencePublicId, Shape shape, Instant now) {
        var n = jdbc.queryForObject("SELECT nextval('opportunity_public_id_seq')", Long.class);
        var id = UUID.randomUUID();
        var publicId = com.isc.edrak.common.PublicIds.format(PREFIX, n);
        jdbc.update("""
                INSERT INTO opportunity (id, public_id, state, experience_id, experience_public_id, experience_version,
                    folded_experiences, domain_code, areas, cross_domain, component, pain, challenges, demand,
                    completeness, rule, outside_suggestions, sessions, objectives, captured_by, created_at, updated_at)
                VALUES (?, ?, 'CANDIDATE', ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?,
                    ?, ?, ?)
                """, id, publicId, experienceId, experiencePublicId, shape.experienceVersion(),
                array(shape.foldedExperiences()), shape.domainCode(), array(shape.areas()), shape.crossDomain(),
                shape.component(), write(shape.pain()), write(shape.challenges()), write(shape.demand()),
                write(shape.completeness()), write(shape.rule()), array(shape.outsideSuggestions()),
                array(shape.sessions()), array(shape.objectives()), shape.capturedBy(), Timestamp.from(now),
                Timestamp.from(now));
        return find(publicId).orElseThrow();
    }

    /** The evaluation's shape, written over the last one (before the opportunity is offered). */
    public void reshape(String publicId, Shape shape, Instant now) {
        jdbc.update("""
                UPDATE opportunity SET experience_version = ?, folded_experiences = ?, domain_code = ?, areas = ?,
                    cross_domain = ?, component = ?, pain = ?::jsonb, challenges = ?::jsonb, demand = ?::jsonb,
                    completeness = ?::jsonb, rule = ?::jsonb, outside_suggestions = ?, sessions = ?, objectives = ?,
                    captured_by = ?, updated_at = ?, record_version = record_version + 1
                WHERE public_id = ?
                """, shape.experienceVersion(), array(shape.foldedExperiences()), shape.domainCode(),
                array(shape.areas()), shape.crossDomain(), shape.component(), write(shape.pain()),
                write(shape.challenges()), write(shape.demand()), write(shape.completeness()), write(shape.rule()),
                array(shape.outsideSuggestions()), array(shape.sessions()), array(shape.objectives()),
                shape.capturedBy(), Timestamp.from(now), publicId);
    }

    /** Only the rule's verdict, for an opportunity whose shape is kept as it was offered. */
    public void ruleNow(String publicId, Map<String, Object> rule, Instant now) {
        jdbc.update("UPDATE opportunity SET rule = ?::jsonb, updated_at = ? WHERE public_id = ?", write(rule),
                Timestamp.from(now), publicId);
    }

    /** A state change guarded by the state it leaves: false when the row was not in one of {@code from}. */
    public boolean move(String publicId, Collection<OpportunityState> from, OpportunityState to, Instant now,
                        String extraSet, Object... extraArgs) {
        var states = from.stream().map(s -> "'" + s.name() + "'").reduce((a, b) -> a + "," + b).orElse("''");
        var args = new java.util.ArrayList<Object>();
        args.add(to.name());
        args.add(Timestamp.from(now));
        args.addAll(java.util.Arrays.asList(extraArgs)); // a column may be set to null
        args.add(publicId);
        return jdbc.update("UPDATE opportunity SET state = ?, updated_at = ?, record_version = record_version + 1"
                + (extraSet == null || extraSet.isBlank() ? "" : ", " + extraSet)
                + " WHERE public_id = ? AND state IN (" + states + ")", args.toArray()) > 0;
    }

    public void delivered(String publicId, String sessionPublicId) {
        jdbc.update("UPDATE opportunity SET delivered_sessions = array_append(delivered_sessions, ?) "
                + "WHERE public_id = ? AND NOT (? = ANY(delivered_sessions))", sessionPublicId, publicId, sessionPublicId);
    }

    public boolean acknowledged(String publicId, String by, Instant now) {
        return jdbc.update("UPDATE opportunity SET acknowledged_by = ?, acknowledged_at = ?, updated_at = ? "
                + "WHERE public_id = ? AND acknowledged_at IS NULL", by, Timestamp.from(now), Timestamp.from(now),
                publicId) > 0;
    }

    public void told(String publicId, Map<String, Object> told) {
        jdbc.update("UPDATE opportunity SET told = ?::jsonb WHERE public_id = ?", write(told), publicId);
    }

    public Optional<Row> find(String publicId) {
        return rows("SELECT * FROM opportunity WHERE public_id = ?", publicId).stream().findFirst();
    }

    public Optional<Row> lock(String publicId) {
        return rows("SELECT * FROM opportunity WHERE public_id = ? FOR UPDATE", publicId).stream().findFirst();
    }

    public List<Row> all() {
        return rows("SELECT * FROM opportunity ORDER BY updated_at DESC");
    }

    public List<Row> inState(OpportunityState state) {
        return rows("SELECT * FROM opportunity WHERE state = ? ORDER BY created_at", state.name());
    }

    /** The opportunity a build request linked to (BUILD_REQUESTED and after; ADR-089). */
    public Optional<Row> forBuildRequest(String buildRequest) {
        return rows("SELECT * FROM opportunity WHERE build_request = ? ORDER BY created_at DESC", buildRequest)
                .stream().findFirst();
    }

    /** The open opportunity whose demand rests on this experience, its own or folded in. */
    public Optional<Row> openFor(String experiencePublicId) {
        return rows("SELECT * FROM opportunity WHERE state NOT IN ('DECLINED','WITHDRAWN') "
                + "AND (experience_public_id = ? OR ? = ANY(folded_experiences)) ORDER BY created_at",
                experiencePublicId, experiencePublicId).stream().findFirst();
    }

    /**
     * The newest opportunity whose demand rests on this experience, in any state, declined and withdrawn included:
     * what EdrakQi's hand-off asks before it hands over on its own (ADR-068). An opportunity that ended without a
     * customer is still an opportunity that exists, so EdrakQi waits rather than reading it as none.
     */
    public Optional<Row> latestFor(String experiencePublicId) {
        return rows("SELECT * FROM opportunity WHERE (experience_public_id = ? OR ? = ANY(folded_experiences)) "
                + "ORDER BY created_at DESC LIMIT 1", experiencePublicId, experiencePublicId).stream().findFirst();
    }

    /** Qualified or offered, not yet acknowledged, and not yet delivered to this session of the builder. */
    public List<Row> notYetDeliveredTo(String addressedTo, String sessionPublicId) {
        return rows("SELECT * FROM opportunity WHERE state IN ('QUALIFIED','OFFERED') AND acknowledged_at IS NULL "
                + "AND lower(addressed_to) = lower(?) AND NOT (? = ANY(delivered_sessions)) ORDER BY qualified_at",
                addressedTo, sessionPublicId);
    }

    /** Past CANDIDATE, in an area: what a Nawaar session there may be told became of it. */
    public List<Row> pastCandidateIn(String domainCode) {
        return rows("SELECT * FROM opportunity WHERE state <> 'CANDIDATE' AND (domain_code = ? OR ? = ANY(areas)) "
                + "ORDER BY updated_at", domainCode, domainCode);
    }

    public Optional<Row> findById(UUID id) {
        return rows("SELECT * FROM opportunity WHERE id = ?", id).stream().findFirst();
    }

    // ── versions (V080) ───────────────────────────────────────────────────

    /** Every version of an opportunity, newest first. */
    public List<Version> versions(UUID opportunityId) {
        return versionRows("SELECT * FROM opportunity_version WHERE opportunity_id = ? ORDER BY version DESC",
                opportunityId);
    }

    public Optional<Version> latestVersion(UUID opportunityId) {
        return versions(opportunityId).stream().findFirst();
    }

    /** The version a person qualified and that still stands, if any. */
    public Optional<Version> confirmedVersion(UUID opportunityId) {
        return versionRows("SELECT * FROM opportunity_version WHERE opportunity_id = ? AND state = 'CONFIRMED'",
                opportunityId).stream().findFirst();
    }

    /** The content hash the row's shape would have as a version now. */
    public String currentHash(UUID opportunityId) {
        return jdbc.queryForObject("SELECT encode(sha256(convert_to((" + SHAPE + ")::text, 'UTF8')), 'hex') "
                + "FROM opportunity o WHERE o.id = ?", String.class, opportunityId);
    }

    /**
     * Cuts the next version, PROPOSED, from the row's shape as it stands. It
     * supersedes the confirmed version, when there is one.
     */
    public Version propose(UUID opportunityId, String by, Instant now) {
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO opportunity_version (id, opportunity_id, version, state, experience_version, shape,
                                                 content_hash, supersedes_version, proposed_by, proposed_at)
                SELECT ?, o.id,
                       coalesce((SELECT max(v.version) FROM opportunity_version v WHERE v.opportunity_id = o.id), 0) + 1,
                       'PROPOSED', o.experience_version, s.shape,
                       encode(sha256(convert_to(s.shape::text, 'UTF8')), 'hex'),
                       (SELECT v.version FROM opportunity_version v WHERE v.opportunity_id = o.id AND v.state = 'CONFIRMED'),
                       ?, ?
                """ + " FROM opportunity o CROSS JOIN LATERAL (SELECT " + SHAPE + " AS shape) s WHERE o.id = ?",
                id, by, Timestamp.from(now), opportunityId);
        return versionRows("SELECT * FROM opportunity_version WHERE id = ?", id).getFirst();
    }

    /** A version's lifecycle move, guarded by the state it leaves: false when it was not in {@code from}. */
    public boolean decide(UUID versionId, String from, String to, String by, Instant at, String reason) {
        return jdbc.update("""
                UPDATE opportunity_version SET state = ?, validated_by = ?, validated_at = ?,
                    rejection_reason = coalesce(?, rejection_reason), record_version = record_version + 1
                WHERE id = ? AND state = ?
                """, to, by, Timestamp.from(at), reason, versionId, from) > 0;
    }

    /** Opportunities with a qualified version standing whose demand rests on this experience: redrawn with it. */
    public List<UUID> qualifiedRestingOn(String experiencePublicId) {
        return jdbc.queryForList("""
                SELECT o.id FROM opportunity o
                WHERE (o.experience_public_id = ? OR ? = ANY(o.folded_experiences))
                  AND EXISTS (SELECT 1 FROM opportunity_version v WHERE v.opportunity_id = o.id AND v.state = 'CONFIRMED')
                """, UUID.class, experiencePublicId, experiencePublicId);
    }

    /** Every opportunity with a qualified version standing: what a graph rebuild draws. */
    public List<UUID> qualified() {
        return jdbc.queryForList("SELECT DISTINCT opportunity_id FROM opportunity_version WHERE state = 'CONFIRMED'",
                UUID.class);
    }

    // ── mapping ───────────────────────────────────────────────────────────

    private List<Version> versionRows(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> new Version((UUID) rs.getObject("id"), (UUID) rs.getObject("opportunity_id"),
                rs.getLong("version"), rs.getString("state"), rs.getLong("experience_version"), map(rs.getString("shape")),
                rs.getString("content_hash"), rs.getObject("supersedes_version") == null ? null
                : rs.getLong("supersedes_version"), rs.getString("proposed_by"), ts(rs, "proposed_at"),
                rs.getString("validated_by"), ts(rs, "validated_at"), rs.getString("rejection_reason")), args);
    }

    private List<Row> rows(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> row(rs), args);
    }

    @SuppressWarnings("unchecked")
    private Row row(ResultSet rs) throws SQLException {
        return new Row((UUID) rs.getObject("id"), rs.getString("public_id"),
                OpportunityState.valueOf(rs.getString("state")), (UUID) rs.getObject("experience_id"),
                rs.getString("experience_public_id"), rs.getLong("experience_version"),
                strings(rs.getArray("folded_experiences")), rs.getString("domain_code"), strings(rs.getArray("areas")),
                rs.getBoolean("cross_domain"), rs.getString("cross_domain_scope"), rs.getString("component"),
                map(rs.getString("pain")), (List<Map<String, Object>>) (List<?>) list(rs.getString("challenges")),
                map(rs.getString("demand")), map(rs.getString("completeness")), map(rs.getString("rule")),
                strings(rs.getArray("outside_suggestions")), strings(rs.getArray("sessions")),
                strings(rs.getArray("objectives")), rs.getString("captured_by"), ts(rs, "created_at"),
                ts(rs, "updated_at"), rs.getString("qualified_by"), rs.getString("qualified_function"),
                ts(rs, "qualified_at"), rs.getString("qualify_note"), rs.getString("addressed_to"),
                strings(rs.getArray("delivered_sessions")), ts(rs, "offered_at"), rs.getString("acknowledged_by"),
                ts(rs, "acknowledged_at"), rs.getString("take_up") == null ? null : map(rs.getString("take_up")),
                ts(rs, "taken_up_at"), rs.getString("declined_by"), ts(rs, "declined_at"),
                rs.getString("decline_reason"), rs.getString("withdrawn_by"), ts(rs, "withdrawn_at"),
                rs.getString("withdraw_reason"), rs.getString("build_request"), ts(rs, "build_requested_at"),
                rs.getString("built_by"), ts(rs, "built_at"), rs.getString("built_note"), map(rs.getString("told")),
                rs.getLong("record_version"));
    }

    private static String ts(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant().toString();
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(String value) {
        return value == null ? Map.of() : json.readValue(value, Map.class);
    }

    @SuppressWarnings("unchecked")
    private List<Object> list(String value) {
        return value == null ? List.of() : json.readValue(value, List.class);
    }

    String write(Object value) {
        return json.writeValueAsString(value == null ? Map.of() : value);
    }

    private static String[] array(List<String> values) {
        return values == null ? new String[0] : values.toArray(String[]::new);
    }
}
