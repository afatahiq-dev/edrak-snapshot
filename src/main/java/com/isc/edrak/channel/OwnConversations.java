package com.isc.edrak.channel;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A person reads what they said (ADR-049 amendment 2, decision 6, amending ADR-049 decision 2). A conversation
 * belongs to whoever it was held with; once a channel link attributes a person's relayed turns to their {@code sub},
 * that person stands, read-only, in every session where such a turn is recorded. They read the whole conversation,
 * the agent's turns too, because a reply makes no sense without what it answered; nothing here writes.
 *
 * <p>Every read is audited before it is served, the way a validator's reading of a person's chat is (ADR-049
 * amendment 1).
 */
@Service
public class OwnConversations {

    public static final String OBJECT_AGENT_SESSION = "AGENT_SESSION";
    public static final String ACTION_LISTED = "OWN_CONVERSATIONS_LISTED";
    public static final String ACTION_READ = "OWN_CONVERSATION_READ";

    /** The most sessions one listing returns, most recently active first. */
    static final int MAX_LISTED = 200;

    private final JdbcTemplate jdbc;
    private final ChannelHandles handles;
    private final AuditService audit;

    public OwnConversations(JdbcTemplate jdbc, ChannelHandles handles, AuditService audit) {
        this.jdbc = jdbc;
        this.handles = handles;
        this.audit = audit;
    }

    /** One session the person spoke in, as listed. */
    public record Held(String publicId, String agent, Instant openedAt, Instant lastActivityAt, int turnsByMe) {
    }

    /** One turn of it; {@code mine} when the turn is attributed to the reader. */
    public record Turn(int sequence, String role, String text, Instant spokenAt, boolean mine) {
    }

    public List<Held> list(CallerIdentity person) {
        requirePerson(person);
        var held = jdbc.query("select s.public_id, s.agent_id, s.opened_at, s.last_activity_at, count(t.id) as mine "
                        + "from agent_session_turn t join agent_session s on s.id = t.session_id "
                        + "where t.speaker_principal_ref = ? "
                        + "group by s.id, s.public_id, s.agent_id, s.opened_at, s.last_activity_at "
                        + "order by s.last_activity_at desc limit " + MAX_LISTED,
                (rs, n) -> new Held(rs.getString("public_id"), rs.getString("agent_id"),
                        rs.getTimestamp("opened_at").toInstant(), rs.getTimestamp("last_activity_at").toInstant(),
                        rs.getInt("mine")),
                person.subject());
        audit.recordRead(person, ACTION_LISTED, OBJECT_AGENT_SESSION, null, null, null,
                Map.of("sessions", held.size()));
        return held;
    }

    /** The session's turns, in order; not found unless at least one is attributed to the reader. */
    public List<Turn> read(CallerIdentity person, String sessionPublicId) {
        requirePerson(person);
        var id = sessionPublicId == null ? "" : sessionPublicId.strip();
        var session = jdbc.query("select s.id from agent_session s where s.public_id = ? and exists ("
                        + "select 1 from agent_session_turn t where t.session_id = s.id and t.speaker_principal_ref = ?)",
                (rs, n) -> rs.getObject("id", UUID.class), id, person.subject()).stream().findFirst()
                .orElseThrow(() -> ChannelRefusals.conversationNotFound(id));
        var turns = jdbc.query("select sequence, role, text, spoken_at, "
                        + "coalesce(speaker_principal_ref = ?, false) as mine "
                        + "from agent_session_turn where session_id = ? order by sequence",
                (rs, n) -> new Turn(rs.getInt("sequence"), rs.getString("role"), rs.getString("text"),
                        rs.getTimestamp("spoken_at").toInstant(), rs.getBoolean("mine")),
                person.subject(), session);
        audit.recordRead(person, ACTION_READ, OBJECT_AGENT_SESSION, session, id, null,
                Map.of("turns", turns.size(), "mine", turns.stream().filter(Turn::mine).count()));
        return turns;
    }

    private void requirePerson(CallerIdentity person) {
        if (!handles.enabled()) {
            throw ChannelRefusals.notEnabled();
        }
        if (person == null || person.isAgent()) {
            throw ChannelRefusals.peopleOnly();
        }
    }
}
