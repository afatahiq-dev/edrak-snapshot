package com.isc.edrak.blueprint;

import com.isc.edrak.common.PublicIds;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The Experience Blueprints (V149): one {@code BLP-} per experience, one version per distinct content. A version is
 * written once and never changed.
 */
@Component
public class BlueprintStore {

    /** One version of a blueprint as the record holds it. */
    public record Version(String blueprint, long version, String experience, UUID experienceId, long experienceVersion,
                          String assembly, Long assemblyVersion, Map<String, Object> content, String sha256,
                          String gateVerdict, Boolean gatePassed, String createdBy, String createdAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public BlueprintStore(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /**
     * The experience's blueprint, made on first need, and held locked until the calling transaction ends: two issues
     * for one experience take their version numbers one after the other.
     */
    String lockFor(UUID experienceId, String experiencePublicId) {
        var held = jdbc.queryForList("SELECT public_id FROM experience_blueprint WHERE experience_id = ? FOR UPDATE",
                String.class, experienceId);
        if (!held.isEmpty()) {
            return held.getFirst();
        }
        var n = jdbc.queryForObject("SELECT nextval('experience_blueprint_public_id_seq')", Long.class);
        jdbc.update("INSERT INTO experience_blueprint (id, public_id, experience_id, experience_public_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?) ON CONFLICT (experience_id) DO NOTHING",
                UUID.randomUUID(), PublicIds.format(PublicIds.BLUEPRINT_PREFIX, n), experienceId, experiencePublicId,
                Timestamp.from(clock.instant()));
        return jdbc.queryForObject("SELECT public_id FROM experience_blueprint WHERE experience_id = ? FOR UPDATE",
                String.class, experienceId);
    }

    /** The newest version of a blueprint, if it has one. */
    Optional<Version> latest(String blueprint) {
        return rows(SELECT + "WHERE b.public_id = ? ORDER BY v.version DESC LIMIT 1", blueprint).stream().findFirst();
    }

    /** Writes the next version. Call holding {@link #lockFor}. */
    Version append(String blueprint, long experienceVersion, String assembly, Long assemblyVersion,
                   Map<String, Object> content, String sha256, String gateVerdict, Boolean gatePassed, String by) {
        var next = latest(blueprint).map(v -> v.version() + 1).orElse(1L);
        jdbc.update("INSERT INTO experience_blueprint_version (id, blueprint_id, version, experience_version, "
                        + "assembly_public_id, assembly_version, content, content_sha256, gate_verdict_ref, gate_passed, "
                        + "created_by, created_at) SELECT ?, b.id, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ? "
                        + "FROM experience_blueprint b WHERE b.public_id = ?",
                UUID.randomUUID(), next, experienceVersion, assembly, assemblyVersion,
                CanonicalJson.canonical(content), sha256, gateVerdict, gateVerdict == null ? null : gatePassed, by,
                Timestamp.from(clock.instant()), blueprint);
        return find(blueprint, next).orElseThrow();
    }

    public Optional<Version> find(String blueprint, long version) {
        return rows(SELECT + "WHERE b.public_id = ? AND v.version = ?", blueprint, version).stream().findFirst();
    }

    /** Every version of the experience's blueprint, newest first; empty when none was issued. */
    public List<Version> forExperience(UUID experienceId) {
        return rows(SELECT + "WHERE b.experience_id = ? ORDER BY v.version DESC", experienceId);
    }

    private static final String SELECT = "SELECT b.public_id, b.experience_public_id, b.experience_id, v.version, "
            + "v.experience_version, v.assembly_public_id, v.assembly_version, v.content::text AS content, "
            + "v.content_sha256, v.gate_verdict_ref, v.gate_passed, v.created_by, v.created_at "
            + "FROM experience_blueprint b JOIN experience_blueprint_version v ON v.blueprint_id = b.id ";

    @SuppressWarnings("unchecked")
    private List<Version> rows(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> new Version(rs.getString("public_id"), rs.getLong("version"),
                rs.getString("experience_public_id"), rs.getObject("experience_id", UUID.class),
                rs.getLong("experience_version"), rs.getString("assembly_public_id"), longOrNull(rs, "assembly_version"),
                json.readValue(rs.getString("content"), Map.class), rs.getString("content_sha256"),
                rs.getString("gate_verdict_ref"), (Boolean) rs.getObject("gate_passed"), rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant().toString()), args);
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }
}
