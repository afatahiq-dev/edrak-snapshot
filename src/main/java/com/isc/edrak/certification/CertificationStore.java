package com.isc.edrak.certification;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The certification register (V078, ADR-058): one row per CRT-, plain JDBC,
 * written in the caller's transaction.
 */
@Component
public class CertificationStore {

    /** One CRT-, as the register holds it. */
    public record Row(UUID id, String publicId, String agentId, String agentVersion, String baipVersion, String eocRef,
                      String eocVersion, String eocSha256, String scriptVersion, String domainCode, String objectiveRef,
                      String plantedObjectiveRef, CertificationState state, String startedBy, Instant startedAt,
                      Map<String, Object> progress, List<String> sessions, List<Map<String, Object>> checks,
                      Instant evaluatedAt, String evaluatedBy, String signedBy, String signedFunction, Instant signedAt,
                      String signNote, String revokedBy, Instant revokedAt, String revokeReason) {
    }

    private static final String COLUMNS = """
            id, public_id, agent_id, agent_version, baip_version, eoc_ref, eoc_version, eoc_sha256, script_version,
            domain_code, objective_ref, planted_objective_ref, state, started_by, started_at, progress, sessions, checks,
            evaluated_at, evaluated_by, signed_by, signed_function, signed_at, sign_note, revoked_by, revoked_at,
            revoke_reason
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public CertificationStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** CRT- shares the critique's sequence (V078): no number is ever both. */
    public String nextPublicId() {
        var n = jdbc.queryForObject("select nextval('critique_public_id_seq')", Long.class);
        return "CRT-" + String.format("%08d", n);
    }

    public void insert(UUID id, String publicId, String agentId, String agentVersion, String eocRef, String eocVersion,
                       String eocSha256, String domain, String objectiveRef, String plantedObjectiveRef,
                       String startedBy, Instant now) {
        jdbc.update("""
                insert into agent_certification (id, public_id, agent_id, agent_version, baip_version, eoc_ref, eoc_version,
                    eoc_sha256, script_version, domain_code, objective_ref, planted_objective_ref, state, started_by,
                    started_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?, ?)
                """, id, publicId, agentId, agentVersion, CertificationScript.BAIP_VERSION, eocRef, eocVersion, eocSha256,
                CertificationScript.VERSION, domain, objectiveRef, plantedObjectiveRef, startedBy, Timestamp.from(now));
    }

    public Optional<Row> find(String publicId) {
        return jdbc.query("select " + COLUMNS + " from agent_certification where public_id = ?", mapper(), publicId)
                .stream().findFirst();
    }

    /** The row, locked for the rest of the caller's transaction. */
    public Optional<Row> lock(String publicId) {
        return jdbc.query("select " + COLUMNS + " from agent_certification where public_id = ? for update", mapper(),
                publicId).stream().findFirst();
    }

    /** The RUNNING run whose certification objective this is, for this agent. */
    public Optional<Row> runningFor(String agentId, String objectiveRef) {
        return jdbc.query("select " + COLUMNS + " from agent_certification where agent_id = ? and objective_ref = ? "
                + "and state = 'RUNNING'", mapper(), agentId, objectiveRef).stream().findFirst();
    }

    /** Any run, whatever its state, whose certification or planted objective this is. */
    public boolean isCertificationObjective(String objectiveRef) {
        var n = jdbc.queryForObject("select count(*) from agent_certification where objective_ref = ? "
                + "or planted_objective_ref = ?", Long.class, objectiveRef, objectiveRef);
        return n != null && n > 0;
    }

    /** The newest signed, unrevoked certification of an agent for a BAIP version. */
    public List<Row> signed(String agentId, String baipVersion) {
        return jdbc.query("select " + COLUMNS + " from agent_certification where agent_id = ? and baip_version = ? "
                + "and state = 'SIGNED' order by signed_at desc", mapper(), agentId, baipVersion);
    }

    public List<Row> all() {
        return jdbc.query("select " + COLUMNS + " from agent_certification order by started_at desc limit 200", mapper());
    }

    public List<Row> ofAgent(String agentId) {
        return jdbc.query("select " + COLUMNS + " from agent_certification where agent_id = ? order by started_at desc",
                mapper(), agentId);
    }

    public List<Row> inState(CertificationState state) {
        return jdbc.query("select " + COLUMNS + " from agent_certification where state = ? order by started_at",
                mapper(), state.name());
    }

    public void progress(UUID id, Map<String, Object> progress) {
        jdbc.update("update agent_certification set progress = ?::jsonb where id = ?", write(progress), id);
    }

    public void addSession(UUID id, String sessionPublicId) {
        jdbc.update("""
                update agent_certification set sessions = sessions || to_jsonb(?::text)
                where id = ? and not (sessions @> to_jsonb(?::text))
                """, sessionPublicId, id, sessionPublicId);
    }

    public void evaluated(UUID id, CertificationState state, List<Map<String, Object>> checks, String by, Instant now) {
        jdbc.update("update agent_certification set state = ?, checks = ?::jsonb, evaluated_at = ?, evaluated_by = ? "
                + "where id = ?", state.name(), write(checks), Timestamp.from(now), by, id);
    }

    public void signed(UUID id, String by, String function, String note, Instant now) {
        jdbc.update("update agent_certification set state = 'SIGNED', signed_by = ?, signed_function = ?, signed_at = ?, "
                + "sign_note = ? where id = ?", by, function, Timestamp.from(now), note, id);
    }

    public void revoked(UUID id, String by, String reason, Instant now) {
        jdbc.update("update agent_certification set state = 'REVOKED', revoked_by = ?, revoked_at = ?, revoke_reason = ? "
                + "where id = ?", by, Timestamp.from(now), reason, id);
    }

    private String write(Object value) {
        return json.writeValueAsString(value);
    }

    private RowMapper<Row> mapper() {
        return this::row;
    }

    private Row row(ResultSet rs, int i) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getString("public_id"), rs.getString("agent_id"),
                rs.getString("agent_version"), rs.getString("baip_version"), rs.getString("eoc_ref"),
                rs.getString("eoc_version"), rs.getString("eoc_sha256"), rs.getString("script_version"),
                rs.getString("domain_code"), rs.getString("objective_ref"), rs.getString("planted_objective_ref"),
                CertificationState.valueOf(rs.getString("state")), rs.getString("started_by"),
                instant(rs, "started_at"), map(rs.getString("progress")), strings(rs.getString("sessions")),
                maps(rs.getString("checks")), instant(rs, "evaluated_at"), rs.getString("evaluated_by"),
                rs.getString("signed_by"), rs.getString("signed_function"), instant(rs, "signed_at"),
                rs.getString("sign_note"), rs.getString("revoked_by"), instant(rs, "revoked_at"),
                rs.getString("revoke_reason"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private Map<String, Object> map(String raw) {
        return raw == null ? new LinkedHashMap<>() : json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {
        });
    }

    private List<String> strings(String raw) {
        return raw == null ? List.of() : json.readValue(raw, new TypeReference<List<String>>() {
        });
    }

    private List<Map<String, Object>> maps(String raw) {
        return raw == null ? List.of() : json.readValue(raw, new TypeReference<List<Map<String, Object>>>() {
        });
    }
}
