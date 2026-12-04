package com.isc.edrak.review;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The build requests handed to the builder agent: one row per hand-off, with
 * the package as it stood. ISSUED when a person hands it over; DELIVERED once
 * a session of the builder has received it or, with the callback on (ADR-101),
 * once the builder's endpoint accepted the notice; ACKNOWLEDGED when the builder
 * acknowledged the intervention; WITHDRAWN when a person takes it back.
 *
 * <p>After ACKNOWLEDGED (ADR-089, V130): BUILDING when the builder says it is
 * building; BUILT when it delivered the build with evidence (where it runs,
 * the version, what was built per step) — the owner's "delivered", named BUILT
 * because DELIVERED already means the request reached a session; LIVE when a
 * person at ISC accepted it. WITHDRAWN stays possible before LIVE.
 */
@Component
public class BuildRequestStore {

    public static final String PREFIX = "BLD";
    public static final String ISSUED = "ISSUED";
    public static final String DELIVERED = "DELIVERED";
    public static final String ACKNOWLEDGED = "ACKNOWLEDGED";
    public static final String WITHDRAWN = "WITHDRAWN";
    public static final String BUILDING = "BUILDING";
    public static final String BUILT = "BUILT";
    public static final String LIVE = "LIVE";

    public record Row(String publicId, String experiencePublicId, long experienceVersion, String assemblyPublicId,
                      Long assemblyVersion, String addressedTo, String state, Map<String, Object> pkg, String issuedBy,
                      String issuedAt, List<String> deliveredSessions, String acknowledgedBy, String acknowledgedAt, String note,
                      String buildingAt, String builtBy, String builtAt, Map<String, Object> delivery, String liveBy,
                      String liveAt, String liveNote, Blueprint blueprint, HandoverGate gate, String restsOn,
                      List<String> promisedGaps) {

        /** A request read before it recorded what it rests on (V153). */
        public Row(String publicId, String experiencePublicId, long experienceVersion, String assemblyPublicId,
                   Long assemblyVersion, String addressedTo, String state, Map<String, Object> pkg, String issuedBy,
                   String issuedAt, List<String> deliveredSessions, String acknowledgedBy, String acknowledgedAt,
                   String note, String buildingAt, String builtBy, String builtAt, Map<String, Object> delivery,
                   String liveBy, String liveAt, String liveNote, Blueprint blueprint, HandoverGate gate) {
            this(publicId, experiencePublicId, experienceVersion, assemblyPublicId, assemblyVersion, addressedTo, state,
                    pkg, issuedBy, issuedAt, deliveredSessions, acknowledgedBy, acknowledgedAt, note, buildingAt,
                    builtBy, builtAt, delivery, liveBy, liveAt, liveNote, blueprint, gate, null, null);
        }

        /**
         * The request as an agent reads it: the gate without a person's override reason ({@link HandoverGate#forAgents()}).
         * What it rests on and the promised gaps stay: a code and ids, not a person's words.
         */
        public Row forAgents() {
            return gate == null || gate.overrideReason() == null ? this
                    : new Row(publicId, experiencePublicId, experienceVersion, assemblyPublicId, assemblyVersion,
                    addressedTo, state, pkg, issuedBy, issuedAt, deliveredSessions, acknowledgedBy, acknowledgedAt,
                    note, buildingAt, builtBy, builtAt, delivery, liveBy, liveAt, liveNote, blueprint,
                    gate.forAgents(), restsOn, promisedGaps);
        }

        /** The request as {@code caller} reads it: an agent never reads a person's override reason. */
        public Row forReader(com.isc.edrak.security.CallerIdentity caller) {
            return caller != null && caller.isAgent() ? forAgents() : this;
        }

        /** A request read before it cited a blueprint (V149) or was asked of the gate (V150): the lifecycle whole. */
        public Row(String publicId, String experiencePublicId, long experienceVersion, String assemblyPublicId,
                   Long assemblyVersion, String addressedTo, String state, Map<String, Object> pkg, String issuedBy,
                   String issuedAt, List<String> deliveredSessions, String acknowledgedBy, String acknowledgedAt,
                   String note, String buildingAt, String builtBy, String builtAt, Map<String, Object> delivery,
                   String liveBy, String liveAt, String liveNote) {
            this(publicId, experiencePublicId, experienceVersion, assemblyPublicId, assemblyVersion, addressedTo, state,
                    pkg, issuedBy, issuedAt, deliveredSessions, acknowledgedBy, acknowledgedAt, note, buildingAt,
                    builtBy, builtAt, delivery, liveBy, liveAt, liveNote, null, null);
        }

        /** A request not yet built: nothing of the lifecycle after ACKNOWLEDGED. */
        public Row(String publicId, String experiencePublicId, long experienceVersion, String assemblyPublicId,
                   Long assemblyVersion, String addressedTo, String state, Map<String, Object> pkg, String issuedBy,
                   String issuedAt, List<String> deliveredSessions, String acknowledgedBy, String acknowledgedAt,
                   String note) {
            this(publicId, experiencePublicId, experienceVersion, assemblyPublicId, assemblyVersion, addressedTo, state,
                    pkg, issuedBy, issuedAt, deliveredSessions, acknowledgedBy, acknowledgedAt, note, null, null, null,
                    null, null, null, null, null, null);
        }
    }

    /**
     * The Experience Blueprint a build request was handed over as (V149): {@code BLP-}, its version and the SHA-256
     * of its canonical content. Null on a request issued before blueprints were.
     */
    public record Blueprint(String ref, long version, String sha256) {

        /** As the package carries it, under {@code blueprint}. */
        public Map<String, Object> asMap() {
            var m = new java.util.LinkedHashMap<String, Object>();
            m.put("ref", ref);
            m.put("version", version);
            m.put("sha256", sha256);
            return m;
        }

        /** The citation in a package, or null when it carries none. */
        static Blueprint of(Object cited) {
            if (cited instanceof Map<?, ?> m && m.get("ref") != null && m.get("version") instanceof Number n
                    && m.get("sha256") != null) {
                return new Blueprint(String.valueOf(m.get("ref")), n.longValue(), String.valueOf(m.get("sha256")));
            }
            return null;
        }
    }

    /**
     * What the constitutional gate said when the request was issued (V150, ADR-068 amendment 1); null on a request
     * issued before V150.
     *
     * @param mode           WATCH, REQUIRE_REASON or REFUSE, as {@code edrak.handover.gate-mode} stood
     * @param outcome        PASSED, OVERRIDDEN or WOULD_REFUSE
     * @param verdictRef     the CGV- verdict on this version, or null when none
     * @param passed         whether that verdict was a PASS
     * @param code           the refusal code that applied, or null on a pass
     * @param failedChecks   the verdict's failed checks (its reasons on a HOLD)
     * @param mandatory      the failure touched a mandatory requirement (ADR-095 §6.4)
     * @param overrideReason the person's written reason, when one was given — a person's words: read by persons, never
     *                       sent to an agent ({@link #forAgents()}); absent from the JSON when none was given
     */
    public record HandoverGate(String mode, String outcome, String verdictRef, Boolean passed, String code,
                               List<String> failedChecks, Boolean mandatory,
                               @com.fasterxml.jackson.annotation.JsonInclude(
                                       com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                               String overrideReason) {

        /** Whether a person handed it over past the gate with a written reason (outcome OVERRIDDEN). */
        @com.fasterxml.jackson.annotation.JsonProperty("overridden")
        public boolean overridden() {
            return HandoverGuard.OVERRIDDEN.equals(outcome);
        }

        /**
         * The gate as an agent reads it (ADR-068 amendment 1, review finding 5): everything but the person's written
         * reason — whether there was an override is {@link #overridden()}.
         */
        public HandoverGate forAgents() {
            return overrideReason == null ? this
                    : new HandoverGate(mode, outcome, verdictRef, passed, code, failedChecks, mandatory, null);
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;

    public BuildRequestStore(JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                             org.springframework.context.ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.events = events;
    }

    /**
     * A build request was issued for an experience (ECD-001 §4). Heard in the issuing transaction: an
     * opportunity resting on the experience links to it (BAIP-001 §12A.2 BUILD_REQUESTED; ADR-057).
     */
    public record Issued(String publicId, String experiencePublicId, long experienceVersion, String addressedTo) {
    }

    public Row issue(String experiencePublicId, long experienceVersion, String assemblyPublicId, Long assemblyVersion,
                     String addressedTo, Map<String, Object> pkg, String issuedBy, String note) {
        var n = jdbc.queryForObject("SELECT nextval('build_request_public_id_seq')", Long.class);
        var id = com.isc.edrak.common.PublicIds.format(PREFIX, n);
        // The blueprint the package cites (V149), in columns beside it so a request is found by what it was handed over as.
        var blueprint = Blueprint.of(pkg.get("blueprint"));
        // What it rests on (V153, audit item 8), in columns beside the package's restsOn and promisedCapabilities.
        var restsOn = pkg.get("restsOn") instanceof String r && !r.isBlank() ? r : null;
        var promised = promisedGapsOf(pkg.get("promisedCapabilities"));
        jdbc.update("INSERT INTO build_request (public_id, experience_public_id, experience_version, assembly_public_id, assembly_version, "
                        + "addressed_to, state, package, issued_by, issued_at, note, blueprint_public_id, blueprint_version, "
                        + "blueprint_sha256, rests_on, promised_gaps) VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, experiencePublicId, experienceVersion, assemblyPublicId, assemblyVersion, addressedTo, ISSUED,
                json.writeValueAsString(pkg), issuedBy, Timestamp.from(clock.instant()), note,
                blueprint == null ? null : blueprint.ref(), blueprint == null ? null : blueprint.version(),
                blueprint == null ? null : blueprint.sha256(), restsOn,
                promised == null ? null : promised.toArray(String[]::new));
        events.publishEvent(new Issued(id, experiencePublicId, experienceVersion, addressedTo));
        return find(id).orElseThrow();
    }

    /** The GAP- ids under the package's {@code promisedCapabilities.gaps}; null when the package carries none. */
    static List<String> promisedGapsOf(Object promised) {
        if (!(promised instanceof Map<?, ?> m) || !(m.get("gaps") instanceof List<?> gaps)) {
            return null;
        }
        return gaps.stream().filter(g -> g instanceof Map<?, ?> gm && gm.get("gap") != null)
                .map(g -> String.valueOf(((Map<?, ?>) g).get("gap"))).toList();
    }

    /**
     * Holds, until the calling transaction ends, the one hand-off lock of this experience. Two hand-offs (a person's
     * and EdrakQi's, or two people's) each read the readiness and then issue; without this both read "not handed
     * over" and both issue. Advisory, so it blocks nothing but another hand-off.
     */
    public void serialiseHandOver(String experiencePublicId) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))", "build_request:" + experiencePublicId);
    }

    public void delivered(String publicId, String sessionPublicId) {
        jdbc.update("UPDATE build_request SET delivered_sessions = array_append(delivered_sessions, ?), "
                + "state = CASE WHEN state = 'ISSUED' THEN 'DELIVERED' ELSE state END WHERE public_id = ? AND NOT (? = ANY(delivered_sessions))",
                sessionPublicId, publicId, sessionPublicId);
    }

    /**
     * The BUILD_REQUESTED notice reached the builder's callback endpoint (V161, ADR-101): recorded in its own columns
     * (the first delivery only), and an ISSUED request becomes DELIVERED. {@code delivered_sessions} is left alone: it
     * lists MCP sessions, which a withdrawal is told in, and a callback is not one.
     */
    public void calledBack(String publicId, java.util.UUID eventId) {
        jdbc.update("UPDATE build_request SET callback_delivered_at = coalesce(callback_delivered_at, ?), "
                        + "callback_event_id = coalesce(callback_event_id, ?), "
                        + "state = CASE WHEN state = 'ISSUED' THEN 'DELIVERED' ELSE state END WHERE public_id = ?",
                Timestamp.from(clock.instant()), eventId, publicId);
    }

    public void acknowledged(String publicId, String by) {
        jdbc.update("UPDATE build_request SET state = ?, acknowledged_by = ?, acknowledged_at = ? WHERE public_id = ? AND state IN ('ISSUED','DELIVERED')",
                ACKNOWLEDGED, by, Timestamp.from(clock.instant()), publicId);
    }

    /** Before LIVE only (ADR-089): what a person accepted into service is not taken back as a request. */
    public void withdraw(String publicId, String by, String reason) {
        jdbc.update("UPDATE build_request SET state = ?, note = coalesce(note || ' | ', '') || ? WHERE public_id = ? AND state NOT IN (?, ?)",
                WITHDRAWN, "withdrawn by " + by + ": " + reason, publicId, WITHDRAWN, LIVE);
    }

    /**
     * Closes the build request's interventions still waiting in the builder's conversations, so none is replayed: a
     * withdrawn request asks nothing any more (V138). Returns the sessions they were in.
     */
    public List<String> closeInterventions(String publicId) {
        return jdbc.queryForList("UPDATE agent_session_event ev SET acknowledged_at = ?, acknowledged_by = ? "
                        + "FROM agent_session s WHERE s.id = ev.session_id AND ev.event_type = 'INTERVENTION' "
                        + "AND ev.payload->>'type' = 'BUILD_REQUEST' AND ev.acknowledged_at IS NULL "
                        + "AND ev.payload->'institutionalContext'->'knowledgeRefs'->>0 = ? RETURNING s.public_id",
                String.class, Timestamp.from(clock.instant()), com.isc.edrak.session.AgentSessionEvent.BY_WITHDRAWN,
                publicId);
    }

    /** ACKNOWLEDGED → BUILDING; false when it was not ACKNOWLEDGED. */
    public boolean building(String publicId) {
        return jdbc.update("UPDATE build_request SET state = ?, building_at = ? WHERE public_id = ? AND state = ?",
                BUILDING, Timestamp.from(clock.instant()), publicId, ACKNOWLEDGED) == 1;
    }

    /** ACKNOWLEDGED, BUILDING or BUILT → BUILT with the delivery's evidence; false otherwise. */
    public boolean built(String publicId, String by, Map<String, Object> delivery) {
        var now = Timestamp.from(clock.instant());
        return jdbc.update("UPDATE build_request SET state = ?, built_by = ?, built_at = ?, delivery = ?::jsonb, "
                        + "building_at = coalesce(building_at, ?) WHERE public_id = ? AND state IN (?, ?, ?)",
                BUILT, by, now, json.writeValueAsString(delivery), now, publicId, ACKNOWLEDGED, BUILDING, BUILT) == 1;
    }

    /** BUILT → LIVE: a person accepted it; false when it was not BUILT. */
    public boolean live(String publicId, String by, String note) {
        return jdbc.update("UPDATE build_request SET state = ?, live_by = ?, live_at = ?, live_note = ? WHERE public_id = ? AND state = ?",
                LIVE, by, Timestamp.from(clock.instant()), note, publicId, BUILT) == 1;
    }

    /** The row, locked for the lifecycle act about to change it. */
    public Optional<Row> lock(String publicId) {
        return rows("SELECT * FROM build_request WHERE public_id = ? FOR UPDATE", publicId).stream().findFirst();
    }

    /** Builds in these states, oldest first: what waits on a person (BUILT) or is in service (LIVE). */
    public List<Row> inState(String state) {
        return rows("SELECT * FROM build_request WHERE state = ? ORDER BY issued_at", state);
    }

    public Optional<Row> find(String publicId) {
        return rows("SELECT * FROM build_request WHERE public_id = ?", publicId).stream().findFirst();
    }

    /** The request that cites a blueprint version, if one does: the newest. */
    public Optional<Row> citing(String blueprintPublicId, long blueprintVersion) {
        return rows("SELECT * FROM build_request WHERE blueprint_public_id = ? AND blueprint_version = ? "
                + "ORDER BY issued_at DESC LIMIT 1", blueprintPublicId, blueprintVersion).stream().findFirst();
    }

    public List<Row> forExperience(String experiencePublicId) {
        return rows("SELECT * FROM build_request WHERE experience_public_id = ? ORDER BY issued_at DESC", experiencePublicId);
    }

    /** What the builder still has in hand: issued or delivered, not yet acknowledged or withdrawn. */
    public List<Row> openFor(String addressedTo) {
        return rows("SELECT * FROM build_request WHERE lower(addressed_to) = lower(?) AND state IN ('ISSUED','DELIVERED') ORDER BY issued_at", addressedTo);
    }

    public List<Row> notYetDeliveredTo(String addressedTo, String sessionPublicId) {
        return rows("SELECT * FROM build_request WHERE lower(addressed_to) = lower(?) AND state IN ('ISSUED','DELIVERED') "
                + "AND NOT (? = ANY(delivered_sessions)) ORDER BY issued_at", addressedTo, sessionPublicId);
    }

    /** What the gate said, written on the request in the transaction that issued it (V150). */
    public void recordGate(String publicId, HandoverGate gate) {
        jdbc.update("UPDATE build_request SET gate_mode = ?, gate_outcome = ?, gate_verdict_ref = ?, gate_passed = ?, "
                        + "gate_code = ?, gate_failed_checks = ?, gate_mandatory = ?, override_reason = ? WHERE public_id = ?",
                gate.mode(), gate.outcome(), gate.verdictRef(), gate.passed(), gate.code(),
                gate.failedChecks() == null ? null : gate.failedChecks().toArray(String[]::new), gate.mandatory(),
                gate.overrideReason(), publicId);
    }

    /** A request past the gate, with the classification of the experience version it hands over (null if unknown). */
    public record PastTheGate(Row row, String classification) {
    }

    /**
     * The requests issued in [from, to) that went past the gate, by a person's override or in WATCH where REFUSE would
     * have refused them, oldest first (ADR-095 §3: counted and reported monthly).
     */
    public List<PastTheGate> pastTheGate(java.time.Instant from, java.time.Instant to) {
        return jdbc.query("SELECT b.*, v.classification AS judged_classification FROM build_request b "
                        + "LEFT JOIN experience e ON e.public_id = b.experience_public_id "
                        + "LEFT JOIN experience_version v ON v.experience_id = e.id AND v.version = b.experience_version "
                        + "WHERE b.gate_outcome IN ('OVERRIDDEN', 'WOULD_REFUSE') AND b.issued_at >= ? AND b.issued_at < ? "
                        + "ORDER BY b.issued_at, b.public_id",
                (rs, i) -> new PastTheGate(row(rs), rs.getString("judged_classification")),
                Timestamp.from(from), Timestamp.from(to));
    }

    private List<Row> rows(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> row(rs), args);
    }

    private static HandoverGate gateOf(java.sql.ResultSet rs) throws java.sql.SQLException {
        var mode = rs.getString("gate_mode");
        if (mode == null) {
            return null;
        }
        var failed = rs.getArray("gate_failed_checks");
        return new HandoverGate(mode, rs.getString("gate_outcome"), rs.getString("gate_verdict_ref"),
                (Boolean) rs.getObject("gate_passed"), rs.getString("gate_code"),
                failed == null ? List.of() : List.of((String[]) failed.getArray()),
                (Boolean) rs.getObject("gate_mandatory"), rs.getString("override_reason"));
    }

    @SuppressWarnings("unchecked")
    private Row row(java.sql.ResultSet rs) throws java.sql.SQLException {
        var arr = rs.getArray("delivered_sessions");
        var delivered = arr == null ? List.<String>of() : List.of((String[]) arr.getArray());
        var ackAt = rs.getTimestamp("acknowledged_at");
        var asmV = rs.getObject("assembly_version");
        var delivery = rs.getString("delivery");
        var promised = rs.getArray("promised_gaps");
        return new Row(rs.getString("public_id"), rs.getString("experience_public_id"), rs.getLong("experience_version"),
                rs.getString("assembly_public_id"), asmV == null ? null : ((Number) asmV).longValue(), rs.getString("addressed_to"),
                rs.getString("state"), json.readValue(rs.getString("package"), Map.class), rs.getString("issued_by"),
                rs.getTimestamp("issued_at").toInstant().toString(), delivered, rs.getString("acknowledged_by"),
                ackAt == null ? null : ackAt.toInstant().toString(), rs.getString("note"),
                at(rs.getTimestamp("building_at")), rs.getString("built_by"), at(rs.getTimestamp("built_at")),
                delivery == null ? null : json.readValue(delivery, Map.class), rs.getString("live_by"),
                at(rs.getTimestamp("live_at")), rs.getString("live_note"),
                rs.getString("blueprint_public_id") == null ? null : new Blueprint(rs.getString("blueprint_public_id"),
                        rs.getLong("blueprint_version"), rs.getString("blueprint_sha256")),
                gateOf(rs), rs.getString("rests_on"),
                promised == null ? null : List.of((String[]) promised.getArray()));
    }

    private static String at(Timestamp t) {
        return t == null ? null : t.toInstant().toString();
    }
}
