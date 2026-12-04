package com.isc.edrak.session.settled;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Where each conversation's digest is kept (V113), so a restart neither forgets what was settled nor reads the
 * conversation again from its first turn. One row per session; a save moves it forward only from the row it was built
 * on, so two builds at once never both land: the second finds the row moved and is dropped, and the next build reads
 * on from the first.
 */
@Component
public class DigestStore {

    /** One stored digest: what was settled, its version, how it was read and the version last handed to the agent. */
    public record Stored(ConversationDigest digest, String version, String readBy, String deliveredVersion) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public DigestStore(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    public Optional<Stored> load(UUID sessionId) {
        var rows = jdbc.query("select digest::text, digest_version, read_by, delivered_version from conversation_digest "
                        + "where session_id = ?",
                (rs, n) -> new Stored(json.readValue(rs.getString(1), ConversationDigest.class), rs.getString(2),
                        rs.getString(3), rs.getString(4)), sessionId);
        return rows.stream().findFirst();
    }

    /** The version alone, and the version last handed over: what a sync reads, one primary-key row, no digest. */
    public Optional<String[]> versions(UUID sessionId) {
        var rows = jdbc.query("select digest_version, delivered_version from conversation_digest where session_id = ?",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2)}, sessionId);
        return rows.stream().findFirst();
    }

    /**
     * Saves the digest built on {@code builtOn} (the last sequence of the digest it read, 0 when there was none).
     *
     * @return the new version, or null when another build moved the row first
     */
    public String save(UUID sessionId, int builtOn, ConversationDigest digest, String readBy) {
        var text = json.writeValueAsString(digest);
        // What was settled, not how far it was read: a turn that settles nothing leaves the version as it was.
        var version = version(json.writeValueAsString(new ConversationDigest(digest.points(), digest.undecided(),
                digest.contradictions(), digest.lastOpenQuestion(), 0)));
        var now = Timestamp.from(clock.instant());
        int n;
        if (builtOn == 0) {
            n = jdbc.update("insert into conversation_digest (session_id, last_sequence, digest, digest_version, read_by, "
                            + "built_at) values (?, ?, ?::jsonb, ?, ?, ?) on conflict (session_id) do update set "
                            + "last_sequence = excluded.last_sequence, digest = excluded.digest, "
                            + "digest_version = excluded.digest_version, read_by = excluded.read_by, "
                            + "built_at = excluded.built_at where conversation_digest.last_sequence = 0",
                    sessionId, digest.lastSequence(), text, version, readBy, now);
        } else {
            n = jdbc.update("update conversation_digest set last_sequence = ?, digest = ?::jsonb, digest_version = ?, "
                            + "read_by = ?, built_at = ? where session_id = ? and last_sequence = ?",
                    digest.lastSequence(), text, version, readBy, now, sessionId, builtOn);
        }
        return n == 1 ? version : null;
    }

    /** The agent has been handed this version. */
    public void delivered(UUID sessionId, String version) {
        jdbc.update("update conversation_digest set delivered_version = ? where session_id = ? "
                + "and delivered_version is distinct from ?", version, sessionId, version);
    }

    /** {@code DG-<12 hex of the digest's hash>}: it changes whenever what was settled does. */
    static String version(String text) {
        try {
            var hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return "DG-" + HexFormat.of().formatHex(hash).substring(0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
