package com.isc.edrak.session.unrecorded;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

/**
 * How far the finder has read each conversation (V110): the last turn sequence it looked at. Kept in the database so
 * a restart neither reads a conversation again from its first turn nor asks twice about words already weighed.
 */
@Component
public class UnrecordedWordsWatermark {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public UnrecordedWordsWatermark(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The last sequence looked at, 0 when the conversation was never read. */
    @Transactional(readOnly = true)
    public int lastLooked(UUID sessionId) {
        var rows = jdbc.queryForList("select last_sequence from unrecorded_words_watermark where session_id = ?",
                Integer.class, sessionId);
        return rows.isEmpty() ? 0 : rows.getFirst();
    }

    /**
     * Claims the turns after the watermark up to {@code upTo} and moves it there; returns where it stood. The row is
     * locked while it moves, so two looks at once never both claim the same turns: the second finds the watermark
     * already at {@code upTo} and reads nothing. Claimed before the reading, so a reading that fails is not retried
     * into a second prompt; the cues read when the model cannot.
     */
    @Transactional
    public int claim(UUID sessionId, int upTo) {
        var now = Timestamp.from(clock.instant());
        jdbc.update("insert into unrecorded_words_watermark (session_id, last_sequence, looked_at) values (?, 0, ?) "
                + "on conflict (session_id) do nothing", sessionId, now);
        var was = jdbc.queryForObject("select last_sequence from unrecorded_words_watermark where session_id = ? "
                + "for update", Integer.class, sessionId);
        if (was < upTo) {
            jdbc.update("update unrecorded_words_watermark set last_sequence = ?, looked_at = ? where session_id = ?",
                    upTo, now, sessionId);
        }
        return was;
    }
}
