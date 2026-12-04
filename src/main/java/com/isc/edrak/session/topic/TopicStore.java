package com.isc.edrak.session.topic;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Where each conversation's topic shifts are kept (V117, {@code conversation_topic}): one row per shift, append-only.
 * The highest version is the current topic; no row is the opening topic. Two writers racing to the same version
 * (the sync's thread and the digest's) cannot both land: the second finds the key taken.
 */
@Component
public class TopicStore {

    /**
     * One recorded shift, as the console may list it.
     *
     * @param version         2 for the first shift, then 3, …
     * @param subject         the subject the conversation moved to
     * @param since           the turn sequence where it began
     * @param shiftedAt       when the conversation moved ({@link Topic#shiftedAt()})
     * @param reason          PERSON_SAID or JUDGEMENTS
     * @param evidenceTurnRef the turn that moved it
     * @param cue             what was matched: the cue phrases, or the judgements' shared words
     */
    public record Row(int version, String subject, long since, Instant shiftedAt, Topic.Reason reason,
                      String evidenceTurnRef, String cue) {
    }

    private static final String COLUMNS = "version, subject, since_sequence, shifted_at, reason, evidence_turn_ref, cue";
    private static final RowMapper<Row> ROW = (rs, n) -> new Row(rs.getInt(1), rs.getString(2), rs.getLong(3),
            rs.getTimestamp(4).toInstant(), Topic.Reason.valueOf(rs.getString(5)), rs.getString(6), rs.getString(7));

    private final JdbcTemplate jdbc;

    public TopicStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The current topic's row, one primary-key read; empty while the conversation is on its opening topic. */
    public Optional<Row> latest(UUID sessionId) {
        return jdbc.query("select " + COLUMNS + " from conversation_topic where session_id = ? "
                + "order by version desc limit 1", ROW, sessionId).stream().findFirst();
    }

    /** Every shift the conversation made, oldest first. */
    public List<Row> history(UUID sessionId) {
        return jdbc.query("select " + COLUMNS + " from conversation_topic where session_id = ? order by version",
                ROW, sessionId);
    }

    /** Records a shift at {@code row.version()}; false when that version was taken first. */
    boolean append(UUID sessionId, Row row) {
        return jdbc.update("insert into conversation_topic (session_id, version, subject, since_sequence, shifted_at, "
                        + "reason, evidence_turn_ref, cue) values (?, ?, ?, ?, ?, ?, ?, ?) "
                        + "on conflict (session_id, version) do nothing",
                sessionId, row.version(), row.subject(), (int) row.since(), Timestamp.from(row.shiftedAt()),
                row.reason().name(), row.evidenceTurnRef(), row.cue()) == 1;
    }
}
