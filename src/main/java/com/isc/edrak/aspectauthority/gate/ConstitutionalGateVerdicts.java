package com.isc.edrak.aspectauthority.gate;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The gate's verdicts on the record (V088). Read by the journey's readiness and by "What needs you", so it depends
 * on nothing but the database.
 */
@Component
public class ConstitutionalGateVerdicts {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ConstitutionalGateVerdicts.class);

    public static final String PREFIX = "CGV";

    /**
     * The latest verdict with what it needs to be reused: when the model last advised, and whether it was recorded
     * while the gate was in dry run (V132).
     */
    record Stored(UUID id, GateVerdict verdict, Instant advisedAt, boolean dryRun) {

        Stored(UUID id, GateVerdict verdict, Instant advisedAt) {
            this(id, verdict, advisedAt, false);
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ConstitutionalGateVerdicts(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The latest verdict on any version of the experience, or empty when the gate never evaluated it. */
    public Optional<GateVerdict> latest(String experienceRef) {
        return latestStored(experienceRef).map(Stored::verdict);
    }

    Optional<Stored> latestStored(String experienceRef) {
        return jdbc.query("SELECT * FROM constitutional_gate_verdict WHERE experience_public_id = ? "
                + "ORDER BY evaluated_at DESC, public_id DESC LIMIT 1", this::row, experienceRef).stream().findFirst();
    }

    /** The latest verdict of every experience whose latest verdict is HOLD or FAIL: what a person may need to read. */
    public List<GateVerdict> heldOrFailed() {
        return jdbc.query("""
                SELECT * FROM (SELECT DISTINCT ON (experience_public_id) * FROM constitutional_gate_verdict
                               ORDER BY experience_public_id, evaluated_at DESC, public_id DESC) latest
                WHERE verdict IN ('HOLD', 'FAIL') ORDER BY evaluated_at""", this::row).stream()
                .map(Stored::verdict).toList();
    }

    /** One row of the verdicts list: the latest verdict on an experience, with what a reader needs to be shown it. */
    public record Listed(GateVerdict verdict, String classification, boolean confirmed) {
    }

    /**
     * The latest verdict on every experience, newest first, optionally only one kind (PASS, HOLD, FAIL): what the
     * dry-run review reads (ADR-089). Each with the classification of the version it judged, for the caller's
     * clearance.
     */
    public List<Listed> latestPerExperience(GateVerdict.Verdict only, int limit) {
        return jdbc.query("""
                SELECT latest.*, v.classification AS judged_classification, v.state AS judged_state
                FROM (SELECT DISTINCT ON (experience_public_id) * FROM constitutional_gate_verdict
                      ORDER BY experience_public_id, evaluated_at DESC, public_id DESC) latest
                JOIN experience_version v ON v.id = latest.experience_version_id
                WHERE (?::text IS NULL OR latest.verdict = ?)
                ORDER BY latest.evaluated_at DESC, latest.public_id DESC LIMIT ?""",
                (rs, n) -> new Listed(row(rs, n).verdict(), rs.getString("judged_classification"),
                        "CONFIRMED".equals(rs.getString("judged_state"))),
                only == null ? null : only.name(), only == null ? null : only.name(), limit);
    }

    /** How many experiences' latest verdict is each of PASS, HOLD and FAIL. */
    public java.util.Map<String, Integer> latestCounts() {
        var out = new java.util.LinkedHashMap<String, Integer>();
        for (var v : GateVerdict.Verdict.values()) {
            out.put(v.name(), 0);
        }
        jdbc.query("""
                SELECT verdict, count(*) FROM (SELECT DISTINCT ON (experience_public_id) verdict FROM constitutional_gate_verdict
                ORDER BY experience_public_id, evaluated_at DESC, public_id DESC) latest GROUP BY verdict""",
                rs -> {
                    out.put(rs.getString(1), rs.getInt(2));
                });
        return out;
    }

    Stored insert(UUID experienceVersionId, GateVerdict v, Instant at, Instant advisedAt, String because) {
        var n = jdbc.queryForObject("SELECT nextval('constitutional_gate_verdict_public_id_seq')", Long.class);
        var id = UUID.randomUUID();
        var publicId = com.isc.edrak.common.PublicIds.format(PREFIX, n);
        jdbc.update("""
                INSERT INTO constitutional_gate_verdict (id, public_id, experience_version_id, experience_public_id,
                    experience_version, verdict, reasons, checks, concerns, vision_addressed, advice_status, advice_model,
                    advised_at, inputs_hash, evaluated_at, reaffirmed_at, because, acted, binding, bound_design_ref,
                    constitution_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)""",
                id, publicId, experienceVersionId, v.experienceRef(), v.experienceVersion(), v.verdict().name(),
                array(v.reasons()), json.writeValueAsString(v.checks()), json.writeValueAsString(v.concerns()),
                json.writeValueAsString(v.visionAddressed()), v.adviceStatus().name(), v.adviceModel(),
                advisedAt == null ? null : Timestamp.from(advisedAt), v.inputsHash(), Timestamp.from(at),
                Timestamp.from(at), because, json.writeValueAsString(v.acted() == null ? Map.of() : v.acted()),
                v.binding() == null ? null : json.writeValueAsString(v.binding()),
                v.binding() == null ? null : v.binding().designRef(),
                v.binding() == null ? null : v.binding().constitution());
        return new Stored(id, v.stored(publicId, at.toString(), v.acted() == null ? Map.of() : v.acted()), advisedAt);
    }

    /**
     * Whether the verdict stands as one recorded in dry run (V132): a dry-run verdict never completes manufacturing
     * (ADR-103 G, audit D-5). A verdict not on the record reads as dry run: what is not stored completes nothing.
     */
    public boolean dryRun(String publicId) {
        return publicId == null || jdbc.queryForList("SELECT dry_run FROM constitutional_gate_verdict WHERE public_id = ?",
                Boolean.class, publicId).stream().findFirst().map(Boolean.TRUE::equals).orElse(true);
    }

    /** The verdict was recorded in dry run (V132): outside dry run it does not make the experience already judged. */
    void markDryRun(UUID id) {
        jdbc.update("UPDATE constitutional_gate_verdict SET dry_run = TRUE WHERE id = ?", id);
    }

    /** A dry-run verdict reaffirmed by the live gate: it stands as the live gate's verdict from now on. */
    void markLive(UUID id) {
        jdbc.update("UPDATE constitutional_gate_verdict SET dry_run = FALSE WHERE id = ?", id);
    }

    void reaffirm(UUID id, Instant at) {
        jdbc.update("UPDATE constitutional_gate_verdict SET reaffirmed_at = ? WHERE id = ?", Timestamp.from(at), id);
    }

    void acted(UUID id, Map<String, Object> acted) {
        jdbc.update("UPDATE constitutional_gate_verdict SET acted = ?::jsonb WHERE id = ?", json.writeValueAsString(acted), id);
    }

    /**
     * Why EdrakQi may not act on {@code verdict}, or empty when it may (ADR-068 s4.4): it must be the stored, latest
     * verdict on its experience, a PASS on the record (not only on the object handed in), on the version that is
     * confirmed now. A verdict object is only a claim; this reads the record.
     */
    public Optional<String> whyNotActable(GateVerdict verdict) {
        if (verdict == null || verdict.id() == null) {
            return Optional.of("no stored verdict was named");
        }
        var latest = latestStored(verdict.experienceRef()).map(Stored::verdict).orElse(null);
        if (latest == null || !latest.id().equals(verdict.id())) {
            return Optional.of(verdict.id() + " is not the latest verdict on " + verdict.experienceRef()
                    + (latest == null ? " (none is stored)" : "; " + latest.id() + " is"));
        }
        if (!latest.passed() || latest.experienceVersion() != verdict.experienceVersion()
                || !java.util.Objects.equals(latest.inputsHash(), verdict.inputsHash())) {
            return Optional.of(verdict.id() + " on the record is " + latest.verdict() + " on v" + latest.experienceVersion()
                    + ", not the PASS it was presented as");
        }
        var confirmed = jdbc.queryForList("SELECT max(v.version) FROM experience_version v JOIN experience e "
                + "ON e.id = v.experience_id WHERE e.public_id = ? AND v.state = 'CONFIRMED'", Long.class,
                verdict.experienceRef()).stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
        if (confirmed == null || confirmed != latest.experienceVersion()) {
            return Optional.of(verdict.id() + " passed v" + latest.experienceVersion() + "; the confirmed version of "
                    + verdict.experienceRef() + " is " + (confirmed == null ? "none" : "v" + confirmed));
        }
        return Optional.empty();
    }

    /**
     * Confirmed experiences with no open build request for their confirmed version, the longest without a verdict
     * first: what the sweep looks at. Readiness itself is computed by the gate; this is only the cheap prefilter.
     */
    List<String> sweepCandidates(int cap) {
        return sweepCandidates(cap, false);
    }

    /**
     * @param everyConfirmed dry run (ADR-089): every confirmed experience with no open build request for its confirmed
     *                       version, whether or not an assembly is confirmed
     */
    List<String> sweepCandidates(int cap, boolean everyConfirmed) {
        if (everyConfirmed) {
            return jdbc.queryForList("""
                    SELECT e.public_id FROM experience e
                    JOIN experience_version v ON v.experience_id = e.id AND v.state = 'CONFIRMED'
                    WHERE NOT EXISTS (SELECT 1 FROM build_request b WHERE b.experience_public_id = e.public_id
                                      AND b.experience_version = v.version AND b.state <> 'WITHDRAWN')
                    ORDER BY (SELECT max(g.reaffirmed_at) FROM constitutional_gate_verdict g
                              WHERE g.experience_public_id = e.public_id) ASC NULLS FIRST, e.public_id
                    LIMIT ?""", String.class, cap);
        }
        return jdbc.queryForList("""
                SELECT e.public_id FROM experience e
                JOIN experience_version v ON v.experience_id = e.id AND v.state = 'CONFIRMED'
                WHERE NOT EXISTS (SELECT 1 FROM build_request b WHERE b.experience_public_id = e.public_id
                                  AND b.experience_version = v.version AND b.state <> 'WITHDRAWN')
                  AND EXISTS (SELECT 1 FROM assembly a JOIN assembly_version av ON av.assembly_id = a.id
                              WHERE a.experience_id = e.id AND av.state = 'CONFIRMED')
                ORDER BY (SELECT max(g.reaffirmed_at) FROM constitutional_gate_verdict g
                          WHERE g.experience_public_id = e.public_id) ASC NULLS FIRST, e.public_id
                LIMIT ?""", String.class, cap);
    }

    private Stored row(ResultSet rs, int n) throws SQLException {
        var reasons = rs.getArray("reasons");
        var advised = rs.getTimestamp("advised_at");
        var verdict = new GateVerdict(rs.getString("public_id"), rs.getString("experience_public_id"),
                rs.getLong("experience_version"), GateVerdict.Verdict.valueOf(rs.getString("verdict")),
                reasons == null ? List.of() : Arrays.stream((Object[]) reasons.getArray()).map(String::valueOf).toList(),
                json.readValue(rs.getString("checks"), new TypeReference<List<GateVerdict.Check>>() { }),
                json.readValue(rs.getString("concerns"), new TypeReference<List<GateVerdict.Concern>>() { }),
                json.readValue(rs.getString("vision_addressed"), new TypeReference<List<GateVerdict.VisionAddressed>>() { }),
                GateVerdict.AdviceStatus.valueOf(rs.getString("advice_status")), rs.getString("advice_model"),
                rs.getTimestamp("evaluated_at").toInstant().toString(), rs.getString("inputs_hash"),
                json.readValue(rs.getString("acted"), new TypeReference<Map<String, Object>>() { }));
        var bound = rs.getString("binding");
        if (bound != null) {
            // ADR-102 A (V162); a verdict stored before it stays unbound. A binding that cannot be read leaves
            // this verdict unbound (it then never completes manufacturing) instead of failing every reader of the
            // verdicts, the attention list among them.
            try {
                verdict = verdict.withBinding(json.readValue(bound, GateVerdict.Binding.class));
            } catch (RuntimeException unreadable) {
                log.warn("{}: the verdict's binding cannot be read and is ignored: {}", rs.getString("public_id"),
                        unreadable.getMessage());
            }
        }
        return new Stored((UUID) rs.getObject("id"), verdict, advised == null ? null : advised.toInstant(),
                rs.getBoolean("dry_run"));
    }

    private static String[] array(List<String> values) {
        return values == null ? new String[0] : values.toArray(String[]::new);
    }
}
