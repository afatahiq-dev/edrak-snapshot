package com.isc.edrak.manufacturing;

import com.isc.edrak.common.PublicIds;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The manufacturing tasks on the record (V136, ADR-093): what each confirmed experience still waits on, one live row
 * per experience and blocker. Written only by the engine; a task is a reading of the record, never a decision, so
 * nothing here is audited as an act (the engine audits what it does about a task).
 */
@Component
public class ManufacturingTasks {

    public static final String PREFIX = "MFT";

    public enum State { OPEN, DRAFTED, WAITING, DONE }

    /**
     * One task.
     *
     * @param blocker   what keeps the experience from ready-to-build: {@code FACET:<code>}, {@code OUTCOME_METRIC},
     *                  {@code PRINCIPLES}, {@code PERSONAS}, {@code ASSEMBLY}, {@code DECISIONS},
     *                  {@code TRANSACTION_PATTERN}, {@code GAP:<GAP-…>}, {@code CRITIC} or {@code GATE}
     * @param kind      the blocker without its subject (FACET, GAP …)
     * @param subject   the facet code or the GAP- id; null for the others
     * @param detail    what the record says about it, in EdrakQi's words
     * @param assignees whom it waits on: {@code person:<sub>}, {@code function:<CODE>} or {@code agent:<id>}
     * @param draftRefs what is in front of them: SUG-, ENR-, ASM- v, DEC-, SES- (a customer-side ask)
     * @param suggested the engine's suggestion, where it makes one (a gap's route and owner)
     */
    public record Task(UUID id, String publicId, String experienceRef, long experienceVersion, String blocker,
                       String kind, String subject, String detail, State state, String assigneeKind,
                       List<String> assignees, List<String> domainCodes, String classification, List<String> draftRefs,
                       Map<String, Object> suggested, Instant since, Instant updatedAt, Instant lastNudgedAt,
                       int nudges, Instant doneAt, String doneBecause) {

        public boolean live() {
            return state != State.DONE;
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ManufacturingTasks(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private static final String COLUMNS = "id, public_id, experience_ref, experience_version, blocker, kind, subject, "
            + "detail, state, assignee_kind, assignees, domain_codes, classification, draft_refs, suggested::text AS s, "
            + "since, updated_at, last_nudged_at, nudges, done_at, done_because";

    @SuppressWarnings("unchecked")
    private Task row(ResultSet rs, int i) throws SQLException {
        var s = rs.getString("s");
        Map<String, Object> suggested = s == null ? Map.of() : json.readValue(s, LinkedHashMap.class);
        return new Task(rs.getObject("id", UUID.class), rs.getString("public_id"), rs.getString("experience_ref"),
                rs.getLong("experience_version"), rs.getString("blocker"), rs.getString("kind"),
                rs.getString("subject"), rs.getString("detail"), State.valueOf(rs.getString("state")),
                rs.getString("assignee_kind"), strings(rs.getArray("assignees")), strings(rs.getArray("domain_codes")),
                rs.getString("classification"), strings(rs.getArray("draft_refs")), suggested,
                instant(rs.getTimestamp("since")), instant(rs.getTimestamp("updated_at")),
                instant(rs.getTimestamp("last_nudged_at")), rs.getInt("nudges"), instant(rs.getTimestamp("done_at")),
                rs.getString("done_because"));
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : List.copyOf(Arrays.asList((String[]) array.getArray()));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    /** The live tasks of one experience, oldest first. */
    public List<Task> live(String experienceRef) {
        return jdbc.query("SELECT " + COLUMNS + " FROM manufacturing_task WHERE experience_ref = ? AND state <> 'DONE' "
                + "ORDER BY since, public_id", this::row, experienceRef);
    }

    /** Every live task, oldest first. */
    public List<Task> live() {
        return jdbc.query("SELECT " + COLUMNS + " FROM manufacturing_task WHERE state <> 'DONE' "
                + "ORDER BY since, public_id", this::row);
    }

    /** The tasks of one experience closed lately, newest first: what the engine saw done. */
    public List<Task> done(String experienceRef, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM manufacturing_task WHERE experience_ref = ? AND state = 'DONE' "
                + "ORDER BY done_at DESC LIMIT ?", this::row, experienceRef, limit);
    }

    public Optional<Task> find(String publicId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM manufacturing_task WHERE public_id = ?", this::row, publicId)
                .stream().findFirst();
    }

    /** What the engine read for one blocker this sweep. */
    public record Reading(String experienceRef, long experienceVersion, String blocker, String kind, String subject,
                         String detail, State state, String assigneeKind, List<String> assignees,
                         List<String> domainCodes, String classification, List<String> draftRefs,
                         Map<String, Object> suggested) {
    }

    /**
     * The live task for the reading's blocker, written as the reading says; a new one when none stands. {@code since}
     * is kept from the standing task: a blocker that only changes its words has not started waiting again.
     *
     * @return the task, and whether it was opened now
     */
    public Upserted upsert(Reading r, Instant now) {
        var standing = jdbc.query("SELECT " + COLUMNS + " FROM manufacturing_task WHERE experience_ref = ? "
                + "AND blocker = ? AND state <> 'DONE'", this::row, r.experienceRef(), r.blocker()).stream().findFirst();
        var suggested = json.writeValueAsString(r.suggested() == null ? Map.of() : r.suggested());
        if (standing.isPresent()) {
            var t = standing.get();
            jdbc.update("UPDATE manufacturing_task SET experience_version = ?, detail = ?, state = ?, assignee_kind = ?, "
                            + "assignees = ?, domain_codes = ?, classification = ?, draft_refs = ?, suggested = ?::jsonb, "
                            + "updated_at = ? WHERE id = ?", r.experienceVersion(), r.detail(), r.state().name(),
                    r.assigneeKind(), r.assignees().toArray(String[]::new), r.domainCodes().toArray(String[]::new),
                    r.classification(), r.draftRefs().toArray(String[]::new), suggested, Timestamp.from(now), t.id());
            return new Upserted(find(t.publicId()).orElseThrow(), false);
        }
        var id = UUID.randomUUID();
        var n = jdbc.queryForObject("SELECT nextval('manufacturing_task_public_id_seq')", Long.class);
        var publicId = PublicIds.format(PREFIX, n == null ? 0 : n);
        jdbc.update("INSERT INTO manufacturing_task (id, public_id, experience_ref, experience_version, blocker, kind, "
                        + "subject, detail, state, assignee_kind, assignees, domain_codes, classification, draft_refs, "
                        + "suggested, since, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)",
                id, publicId, r.experienceRef(), r.experienceVersion(), r.blocker(), r.kind(), r.subject(), r.detail(),
                r.state().name(), r.assigneeKind(), r.assignees().toArray(String[]::new),
                r.domainCodes().toArray(String[]::new), r.classification(), r.draftRefs().toArray(String[]::new),
                suggested, Timestamp.from(now), Timestamp.from(now));
        return new Upserted(find(publicId).orElseThrow(), true);
    }

    public record Upserted(Task task, boolean opened) {
    }

    /** The task is done: the record no longer shows its blocker. */
    public void close(UUID id, String because, Instant now) {
        jdbc.update("UPDATE manufacturing_task SET state = 'DONE', done_at = ?, done_because = ?, updated_at = ? "
                + "WHERE id = ? AND state <> 'DONE'", Timestamp.from(now), because, Timestamp.from(now), id);
    }

    /** The task was raised again on "What needs you". */
    public void nudged(UUID id, Instant now) {
        jdbc.update("UPDATE manufacturing_task SET last_nudged_at = ?, nudges = nudges + 1 WHERE id = ?",
                Timestamp.from(now), id);
    }

    /** The experiences with a live task, the longest-waiting first. */
    public List<String> experiencesWaiting() {
        return jdbc.queryForList("SELECT experience_ref FROM manufacturing_task WHERE state <> 'DONE' "
                + "GROUP BY experience_ref ORDER BY min(since)", String.class);
    }

    /** The drafts a ruling rejected on this task: not put in front of the expert again. */
    public List<String> rejected(UUID taskId) {
        return jdbc.queryForList("SELECT suggestion_ref FROM manufacturing_ruling WHERE task_id = ? "
                + "AND decision = 'REJECTED'", String.class, taskId);
    }

    /** The rulings on one task, oldest first. */
    public List<Map<String, Object>> rulings(UUID taskId) {
        var out = new ArrayList<Map<String, Object>>();
        for (var m : jdbc.queryForList("SELECT suggestion_ref, decision, reason, filed_ref, filed_version, confirmed, "
                + "ruled_by, ruled_at::text AS ruled_at FROM manufacturing_ruling WHERE task_id = ? ORDER BY ruled_at",
                taskId)) {
            out.add(new LinkedHashMap<>(m));
        }
        return out;
    }

    /** An expert's act on a draft (V136). */
    public void ruled(Task task, String suggestionRef, String decision, String reason, String filedRef,
                      Long filedVersion, boolean confirmed, String by, Instant at) {
        ruled(task, suggestionRef, decision, reason, filedRef, filedVersion, confirmed, by, at, null, null);
    }

    /**
     * An expert's act on a draft, with what the consistency check of ruling A6 found for the words filed (V139):
     * CLEAR, CONFLICT_CORRECTED or UNRESOLVED_ACKNOWLEDGED, and the check's candidates, conflicts and model.
     */
    public void ruled(Task task, String suggestionRef, String decision, String reason, String filedRef,
                      Long filedVersion, boolean confirmed, String by, Instant at, String consistency,
                      Map<String, Object> consistencyDetail) {
        jdbc.update("INSERT INTO manufacturing_ruling (id, task_id, task_public_id, experience_ref, blocker, "
                        + "suggestion_ref, decision, reason, filed_ref, filed_version, confirmed, ruled_by, ruled_at, "
                        + "consistency, consistency_detail) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)",
                UUID.randomUUID(), task.id(), task.publicId(), task.experienceRef(), task.blocker(), suggestionRef,
                decision, reason, filedRef, filedVersion, confirmed, by, Timestamp.from(at), consistency,
                consistencyDetail == null ? null : json.writeValueAsString(consistencyDetail));
    }

}
