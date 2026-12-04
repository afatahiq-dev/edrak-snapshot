package com.isc.edrak.wire;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One conversation between EdrakQi and an agent, as a conversation.
 *
 * <p>The owner asked on 17 October 2026 why he could not see "the conversation
 * between EdrakQi and other surrounding agents". The wire showed packets: tool
 * names and JSON. What EdrakQi said lived in two places a packet list does not
 * read as speech — the session's own log ({@code agent_session_event}), and
 * the answers to the agent's calls — and what the person said lived in the
 * synced turns. Measured that day in production: 35,000 inbound rows, three
 * outbound notifications, and 2,172 events EdrakQi had written into sessions in
 * three days. The three were not a capture gap. An event goes out live only
 * while the agent holds an MCP channel bound to that very session in this
 * instance's memory; everything else waits on the log and reaches the agent
 * inside the answer to a later {@code relationship_resume} or
 * {@code session_events}, which the wire holds as an inbound row.
 *
 * <p>So this merges, for one session and in time order:
 *
 * <ul>
 *   <li>what the agent did — its calls, heard on the wire, each one line
 *       (recorded turns, asked recall, proposed a pain, acknowledged);</li>
 *   <li>what the person said — the synced turns, the person's words as they
 *       are on the record;</li>
 *   <li>what EdrakQi said — every event in the session's log (interventions
 *       with their message, the negotiation's offers and counters, governance
 *       acts and notices, control) and its answer or refusal to each call, with
 *       how far each event got: received, sent live but not yet confirmed, a
 *       live push that failed, or still waiting on the log.</li>
 * </ul>
 *
 * <p>An outbound frame is not receipt. A row ANSWERED means the frame was
 * written to an open stream; a half-open connection, or (before 18 October
 * 2026) an MCP session the transport no longer held, takes a write and
 * delivers nothing. The agent has an event only when the record says so: it
 * acknowledged it (or claimed it on a resume), or an answer to one of its own
 * calls carried it. That is the only thing this calls received.
 *
 * <p>Noise is counted, not dropped: a run of bare reconnects, empty syncs,
 * routine session control and stream bookkeeping between two things worth
 * reading becomes one line that says how many of each. Every line names the
 * wire rows it came from, so the packets stay one click away.
 *
 * <p>On 19 October 2026 the owner saw Labeeb's turns and the person's, and not
 * EdrakQi's. So every answer EdrakQi gives is a line of EdrakQi's with a
 * summary of what it did ({@link WireAnswerSummary}); a context update says
 * what changed, the same one repeated is said once with how many times; a
 * call that named no session is heard in the session its MCP channel was
 * bound to; and in EdrakQi's own chats its turns are its own and the tools it
 * called there are merged in.
 *
 * <p>The lines are structured, never sentences: the console says them in the
 * reader's language. What a party said — a message, a quote — is carried as it
 * was said.
 */
@Component
public class WireDialogue {

    /** The most items read from each source for one page. */
    static final int MOST = 400;
    /** How much of an ask or an answer one line carries. */
    static final int ASK_CHARS = 300;
    static final int SAY_CHARS = 600;
    /** What is read of a body to find what it said; a resume's events are capped at 64 KB, so this holds them. */
    private static final int BODY_CHARS = 262_144;
    /** How many wire rows one counted line links to. */
    private static final int QUIET_LINKS = 20;

    /**
     * How far an event EdrakQi wrote got, strongest evidence first: the agent
     * has it (acknowledged, or carried in an answer to its own call); it was
     * written to an open stream and nothing yet confirms it; every live push
     * of it failed; or it was never pushed and waits on the log.
     */
    public static final String RECEIVED = "RECEIVED";
    public static final String SENT = "SENT";
    public static final String FAILED = "FAILED";
    public static final String WAITING = "WAITING";

    /** Who speaks on a line. */
    public static final String AGENT = "AGENT";
    public static final String EDRAKQI = "EDRAKQI";
    public static final String PERSON = "PERSON";
    public static final String QUIET = "QUIET";

    /** Session control worth a line of its own; the rest of the bookkeeping is counted. */
    private static final Set<String> CONTROL_WORTH_SAYING = Set.of("OPENED", "SUSPENDED", "CLOSING", "CLOSED",
            "SEALED", "WITHDRAWN", "BRIEFED", "PAUSED", "DISCARDED");

    /** Where an ask is found in a call's arguments, in the order a reader would look. */
    private static final List<String> ASK_KEYS = List.of("query", "question", "text", "statement", "painStatement",
            "title", "name", "summary", "purpose", "description", "reason", "topic", "note");

    /** Where an answer's one line is found. */
    private static final List<String> SAY_KEYS = List.of("note", "message", "summary", "answer", "insistence",
            "reason", "verdict", "state");

    /** Where a refusal says why, when the wire holds no error text of its own. */
    private static final List<String> WHY_KEYS = List.of("note", "message", "reason", "error", "detail", "title",
            "insistence", "summary");

    /** How much of an answer EdrakQi gave itself in an agent chat a line carries, for the reader to open. */
    static final int BODY_SHOWN = 16_384;
    private static final int ASK_SHOWN = 4_096;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final org.springframework.beans.factory.ObjectProvider<ChatLookups> chats;

    public WireDialogue(JdbcTemplate jdbc, ObjectMapper json) {
        this(jdbc, json, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WireDialogue(JdbcTemplate jdbc, ObjectMapper json,
                        org.springframework.beans.factory.ObjectProvider<ChatLookups> chats) {
        this.jdbc = jdbc;
        this.json = json;
        this.chats = chats;
    }

    /**
     * What EdrakQi looked up and did in an agent chat of its own
     * ({@code console/}, {@code conversation/}): its in-process tools answer
     * there without crossing the wire, so the chat's own record is the only
     * place they are. The console implements it; the wire does not reach into
     * the console's internals.
     */
    public interface ChatLookups {
        /** The chat's tool calls bound to this relationship session, oldest first; empty when there is no chat. */
        List<Looked> lookups(String sessionPublicId);
    }

    /**
     * One tool call EdrakQi made in its own chat, and what came back.
     *
     * @param at the moment it sits at: the chat records no time per call, so a
     *           call sits just before the next thing said, in the order made
     */
    public record Looked(Instant at, String tool, Map<String, Object> input, boolean refused, String answer) {
    }

    // ── what is served ──────────────────────────────────────────────────

    /**
     * One line of the conversation.
     *
     * @param at      when it was said: a call when it was made, an answer when it came back
     * @param speaker AGENT, EDRAKQI, PERSON, or QUIET for counted bookkeeping
     * @param kind    what it was: a TOOL call, SYNC, RESUME, OPEN, CLOSE, ACK, READ, a TURN, an INTERVENTION,
     *                GOVERNANCE_ACTION, EXTERNAL_GOVERNANCE_NOTICE, CONTROL, CONTEXT (a context update), DELTA (a
     *                directive being written), EVENT, ANSWER, REFUSAL, CONSULT, LOOKUP (a tool EdrakQi called in its
     *                own chat), or QUIET
     * @param subject the tool, the intervention type (OFFER, KNOWLEDGE_GAP …), the act or the control
     * @param text    what was said, as it was said: the ask, the message, the person's words
     * @param facts   what a reader needs beside it (sequence, priority, counts, acknowledgement, delivery)
     * @param wire    the wire rows this line came from, oldest first
     * @param quiet   on a QUIET line, how many of each kind it stands for
     * @param until   on a QUIET line, when the last of them was
     */
    public record WireDialogueLine(Instant at, String speaker, String kind, String subject, String text,
                                   Map<String, Object> facts, List<String> wire, Map<String, Long> quiet,
                                   Instant until) {
    }

    /**
     * One page of one conversation, oldest line first.
     *
     * @param older        where the page before this one ends ({@code before} for the next read), or null
     *                     when this page reaches the start
     * @param consoleChat  whether this is the console's own chat with a person, which ADR-073 leaves out
     * @param heard        rows on the wire, events in the log and turns on the record this page read
     * @param discarded    whether a validator discarded the conversation (V111): closed, never a source
     */
    public record WireDialogueRead(String sessionId, String agentId, String agentClass, String state,
                                   String purpose, boolean consoleChat, List<WireDialogueLine> lines,
                                   Map<String, Long> heard, Instant older, boolean discarded) {
    }

    /** One conversation in the list: who, how much, and when it last moved; discarded when a validator said it was no source. */
    public record WireConversationRow(String sessionId, String agentId, String agentClass, String state,
                                      String purpose, boolean consoleChat, Instant openedAt, Instant lastActivity,
                                      long wireRows, long events, long interventions, long turns, long personTurns,
                                      boolean discarded, String match) {
    }

    /**
     * One agent's conversations together.
     *
     * @param outbound true for an agent EdrakQi calls (Helix) rather than one that calls EdrakQi: its exchanges
     *                 are on the wire and name no session
     */
    public record WireAgentRow(String agentId, boolean outbound, boolean consoleChat, long sessions,
                               long wireRows, long events, long interventions, long turns, Instant lastActivity) {
    }

    public record WireConversationsRead(List<WireAgentRow> agents, List<WireConversationRow> conversations) {
    }

    // ── what is read ────────────────────────────────────────────────────

    /** A wire row, with as much of both bodies as a line needs, and whether the capture cut its body. */
    record Heard(String id, Instant at, String channel, String direction, String tool, String endpoint,
                 String outcome, Integer status, String error, long durationMs, String request, String response,
                 boolean truncated) {
        Heard(String id, Instant at, String channel, String direction, String tool, String endpoint,
              String outcome, Integer status, String error, long durationMs, String request, String response) {
            this(id, at, channel, direction, tool, endpoint, outcome, status, error, durationMs, request, response,
                    false);
        }
    }

    /** An event EdrakQi wrote into the session. */
    record Said(long sequence, String type, Map<String, Object> payload, Instant at, boolean requiresAck,
                Instant acknowledgedAt, String acknowledgedBy, int replays) {
    }

    /**
     * A turn the agent synced: the person's words, or the agent's own to the
     * person — or, in EdrakQi's own chat, EdrakQi's words ({@code byEdrakQi}).
     */
    record Spoken(long sequence, String role, String speakerFunction, String text, Instant spokenAt,
                  Instant recordedAt, boolean byEdrakQi) {
        Spoken(long sequence, String role, String speakerFunction, String text, Instant spokenAt, Instant recordedAt) {
            this(sequence, role, speakerFunction, text, spokenAt, recordedAt, false);
        }
    }

    /**
     * One page of the conversation in {@code sessionRef}, ending before
     * {@code before} (or now), at most {@code limit} items from each source.
     */
    public WireDialogueRead read(String sessionRef, Instant before, int limit) {
        var most = Math.max(1, Math.min(limit, MOST));
        var session = jdbc.query("""
                        select id, agent_id, agent_class, agent_version, state, purpose,
                               discarded_at is not null as discarded
                        from agent_session where public_id = ?""",
                (rs, n) -> new Object[]{rs.getObject("id", UUID.class), rs.getString("agent_id"),
                        rs.getString("agent_class"), rs.getString("agent_version"), rs.getString("state"),
                        rs.getString("purpose"), rs.getBoolean("discarded")},
                sessionRef);
        var meta = session.isEmpty() ? null : session.getFirst();
        var sessionId = meta == null ? null : (UUID) meta[0];
        var cut = before == null ? null : java.sql.Timestamp.from(before);

        var heard = new ArrayList<>(jdbc.query(HEARD_COLUMNS + "from mcp_exchange where session_public_id = ?"
                        + (cut == null ? "" : " and occurred_at < ?") + " order by occurred_at desc, id desc limit ?",
                this::heard, cut == null ? new Object[]{sessionRef, most} : new Object[]{sessionRef, cut, most}));
        heard.addAll(untagged(sessionRef, cut, most));
        heard.sort(Comparator.comparing(Heard::at).thenComparing(Heard::id).reversed());
        if (heard.size() > most) {
            heard = new ArrayList<>(heard.subList(0, most));
        }
        var agentChat = meta != null && edrakQiChat((String) meta[3]);
        List<Said> said = sessionId == null ? List.of() : jdbc.query("""
                        select sequence, event_type, payload::text as payload, created_at, requires_ack,
                               acknowledged_at, acknowledged_by, replay_count
                        from agent_session_event where session_id = ?"""
                        + (cut == null ? "" : " and created_at < ?") + " order by created_at desc, sequence desc limit ?",
                (rs, n) -> new Said(rs.getLong("sequence"), rs.getString("event_type"), map(rs.getString("payload")),
                        rs.getTimestamp("created_at").toInstant(), rs.getBoolean("requires_ack"),
                        instant(rs.getTimestamp("acknowledged_at")), rs.getString("acknowledged_by"),
                        rs.getInt("replay_count")),
                cut == null ? new Object[]{sessionId, most} : new Object[]{sessionId, cut, most});
        // In EdrakQi's own chat the session's agent is EdrakQi's surface, and
        // an AGENT turn is EdrakQi's words unless it names a counterpart: the
        // chat writes EdrakQi's as a-N with no principal, the agent's own
        // (Labeeb speaking for itself) as c-N under its id.
        List<Spoken> spoken = sessionId == null ? List.of() : jdbc.query("""
                        select sequence, role, speaker_function, text, spoken_at, recorded_at, turn_ref,
                               speaker_principal_ref is null as no_principal
                        from agent_session_turn where session_id = ?"""
                        + (cut == null ? "" : " and recorded_at < ?") + " order by recorded_at desc, sequence desc limit ?",
                (rs, n) -> new Spoken(rs.getLong("sequence"), rs.getString("role"), rs.getString("speaker_function"),
                        rs.getString("text"), rs.getTimestamp("spoken_at").toInstant(),
                        rs.getTimestamp("recorded_at").toInstant(),
                        agentChat && byEdrakQi(rs.getString("role"), rs.getString("turn_ref"),
                                rs.getBoolean("no_principal"))),
                cut == null ? new Object[]{sessionId, most} : new Object[]{sessionId, cut, most});
        var looked = agentChat ? lookups(sessionRef, cut, most) : List.<Looked>of();

        // A source that filled its page may hold more before its oldest item;
        // the page starts there for every source, so no source leaves a gap
        // the next page would have to explain.
        Instant older = null;
        if (heard.size() >= most) {
            older = later(older, heard.getLast().at());
        }
        if (said.size() >= most) {
            older = later(older, said.getLast().at());
        }
        if (spoken.size() >= most) {
            older = later(older, spoken.getLast().recordedAt());
        }
        if (looked.size() >= most) {
            older = later(older, looked.getLast().at());
        }
        List<Heard> kept = heard;
        if (older != null) {
            var from = older;
            kept = heard.stream().filter(h -> !h.at().isBefore(from)).toList();
            said = said.stream().filter(s -> !s.at().isBefore(from)).toList();
            spoken = spoken.stream().filter(t -> !t.recordedAt().isBefore(from)).toList();
            looked = looked.stream().filter(l -> !l.at().isBefore(from)).toList();
        }

        var agentId = meta == null ? null : (String) meta[1];
        var counts = new LinkedHashMap<String, Long>();
        counts.put("wire", (long) kept.size());
        counts.put("events", (long) said.size());
        counts.put("turns", (long) spoken.size());
        if (agentChat) {
            counts.put("lookups", (long) looked.size());
        }
        return new WireDialogueRead(sessionRef, agentId, meta == null ? null : (String) meta[2],
                meta == null ? null : (String) meta[4], meta == null ? null : (String) meta[5],
                meta != null && consoleChat((String) meta[3]),
                collapse(merge(kept, said, spoken, looked, this::map, this::value)), counts, older,
                meta != null && (Boolean) meta[6]);
    }

    private static final String HEARD_COLUMNS = "select id, occurred_at, channel, direction, tool_name, endpoint_name, "
            + "outcome, status_code, error_text, duration_ms, left(request_body::text, " + BODY_CHARS
            + ") as request, left(response_body, " + BODY_CHARS + ") as response, truncated, mcp_session_id ";

    private Heard heard(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Heard(rs.getString("id"), rs.getTimestamp("occurred_at").toInstant(),
                rs.getString("channel"), rs.getString("direction"), rs.getString("tool_name"),
                rs.getString("endpoint_name"), rs.getString("outcome"), (Integer) rs.getObject("status_code"),
                rs.getString("error_text"), rs.getLong("duration_ms"), rs.getString("request"),
                rs.getString("response"), rs.getBoolean("truncated"));
    }

    /**
     * The calls an agent made on an MCP channel bound to this session that
     * named no session: {@code edrak.recall_experience},
     * {@code edrak.get_definitions} and the other reads take no
     * {@code sessionId}, and before 19 October 2026 the wire took the session
     * from that argument alone — 120 rows in a week went untagged though
     * their MCP session tied them to one. A channel can carry more than one
     * session over its life; a row belongs to the session whose own calls on
     * that channel most recently began before it (the binding then in force),
     * or, before any, to the first. Read by {@code mcp_exchange_by_mcp_session}
     * (V109), never by a scan.
     */
    private List<Heard> untagged(String sessionRef, java.sql.Timestamp cut, int most) {
        var channels = jdbc.queryForList("""
                        select distinct mcp_session_id from mcp_exchange
                        where session_public_id = ? and mcp_session_id is not null""", String.class, sessionRef);
        if (channels.isEmpty()) {
            return List.of();
        }
        var ids = channels.toArray(String[]::new);
        // When each session began on each channel, from the tagged rows.
        var began = new LinkedHashMap<String, List<Map.Entry<Instant, String>>>();
        jdbc.query("""
                        select mcp_session_id, session_public_id, min(occurred_at) as began from mcp_exchange
                        where mcp_session_id = any(?) and session_public_id is not null
                        group by mcp_session_id, session_public_id""",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> began
                        .computeIfAbsent(rs.getString("mcp_session_id"), k -> new ArrayList<>())
                        .add(Map.entry(rs.getTimestamp("began").toInstant(), rs.getString("session_public_id"))),
                (Object) ids);
        began.values().forEach(l -> l.sort(Map.Entry.comparingByKey()));
        var rows = jdbc.query(HEARD_COLUMNS + "from mcp_exchange where session_public_id is null "
                        + "and mcp_session_id = any(?)" + (cut == null ? "" : " and occurred_at < ?")
                        + " order by occurred_at desc, id desc limit ?",
                (rs, n) -> Map.entry(rs.getString("mcp_session_id"), heard(rs, n)),
                cut == null ? new Object[]{ids, most} : new Object[]{ids, cut, most});
        var out = new ArrayList<Heard>();
        for (var row : rows) {
            if (sessionRef.equals(owner(began.getOrDefault(row.getKey(), List.of()), row.getValue().at()))) {
                out.add(row.getValue());
            }
        }
        return out;
    }

    /** The session a channel was bound to at {@code at}: the latest to begin before it, or the first. */
    static String owner(List<Map.Entry<Instant, String>> began, Instant at) {
        String found = began.isEmpty() ? null : began.getFirst().getValue();
        for (var b : began) {
            if (!b.getKey().isAfter(at)) {
                found = b.getValue();
            }
        }
        return found;
    }

    /** EdrakQi's chat's own tool calls, newest first like every other source, at most {@code most}. */
    private List<Looked> lookups(String sessionRef, java.sql.Timestamp cut, int most) {
        var provider = chats == null ? null : chats.getIfAvailable();
        if (provider == null) {
            return List.of();
        }
        List<Looked> all;
        try {
            all = provider.lookups(sessionRef);
        } catch (RuntimeException unreadable) {
            // A chat whose stored history cannot be read still has its turns
            // and its wire; the page goes without its lookups.
            return List.of();
        }
        var before = cut == null ? null : cut.toInstant();
        var newest = new ArrayList<Looked>();
        for (var i = all.size() - 1; i >= 0 && newest.size() < most; i--) {
            if (before == null || all.get(i).at().isBefore(before)) {
                newest.add(all.get(i));
            }
        }
        return newest;
    }

    /** EdrakQi's words in its own chat: an AGENT turn it wrote (a-N), or one that names no counterpart. */
    static boolean byEdrakQi(String role, String turnRef, boolean noPrincipal) {
        if (!"AGENT".equals(role)) {
            return false;
        }
        if (turnRef != null && turnRef.startsWith("a-")) {
            return true;
        }
        return noPrincipal && (turnRef == null || !turnRef.startsWith("c-"));
    }

    /** Every conversation, the agents they belong to, newest activity first. */
    public WireConversationsRead conversations(String agent, int limit) {
        return conversations(agent, limit, WireAccess.Reach.VALIDATOR);
    }

    /**
     * The agent whose conversation a session is: the agent holding it, or
     * null when no session has this id (ADR-092 decides a reading by it).
     */
    public String agentOf(String sessionRef) {
        return jdbc.query("select agent_id from agent_session where public_id = ?",
                (rs, n) -> rs.getString("agent_id"), sessionRef).stream().findFirst().orElse(null);
    }

    /**
     * Every conversation within {@code reach}, the agents they belong to,
     * newest activity first: a person given the wire of named agents reads
     * those agents' conversations, and those agents in the list, and no other
     * (ADR-092). A conversation is the agent's that holds its session; an
     * agent EdrakQi calls out to is matched by its endpoint.
     */
    public WireConversationsRead conversations(String agent, int limit, WireAccess.Reach reach) {
        return conversations(agent, null, limit, reach);
    }

    /** The shortest and longest words a search takes. */
    static final int SEARCH_MIN = 2;
    static final int SEARCH_MAX = 200;

    /**
     * The conversations within {@code reach} that hold {@code q}, as {@link #conversations(String, int,
     * WireAccess.Reach)} lists them: in the session's id, its purpose, who a turn was spoken by, what anyone said in it,
     * or what EdrakQi said into it (owner, 22 November 2026: "add a search box to the Conversations page"). Each row
     * carries {@code match}, a few words around the first place it was found. Case is ignored; the words are matched
     * as written, never as a pattern.
     */
    public WireConversationsRead conversations(String agent, String q, int limit, WireAccess.Reach reach) {
        var most = Math.max(1, Math.min(limit, 500));
        var words = q == null ? "" : q.strip();
        if (!words.isEmpty() && (words.length() < SEARCH_MIN || words.length() > SEARCH_MAX)) {
            throw new IllegalArgumentException("Search for " + SEARCH_MIN + " to " + SEARCH_MAX + " characters.");
        }
        var searching = !words.isEmpty();
        var like = "%" + words.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        var only = agent != null && !agent.isBlank();
        var narrowed = !reach.everything();
        var where = new ArrayList<String>();
        var args = new ArrayList<Object>();
        if (only) {
            where.add("s.agent_id = ?");
            args.add(agent.trim());
        }
        if (narrowed) {
            where.add("lower(s.agent_id) = any(?)");
            args.add(reach.array());
        }
        if (searching) {
            where.add("""
                    (s.public_id ilike ? escape '\\' or coalesce(s.purpose, '') ilike ? escape '\\'
                     or m.text is not null
                     or exists (select 1 from agent_session_turn x where x.session_id = s.id
                                and x.speaker_principal_ref ilike ? escape '\\')
                     or exists (select 1 from agent_session_event v where v.session_id = s.id
                                and v.event_type = 'INTERVENTION' and v.payload ->> 'message' ilike ? escape '\\'))""");
            args.addAll(List.of(like, like, like, like));
        }
        args.add(most);
        var leading = new ArrayList<Object>();
        if (searching) {
            leading.add(like);
        }
        leading.addAll(args);
        var rows = jdbc.query("""
                        with w as (select session_public_id as sid, count(*) as n, max(occurred_at) as last
                                   from mcp_exchange where session_public_id like 'SES-%' group by session_public_id),
                             e as (select session_id, count(*) as n,
                                          count(*) filter (where event_type = 'INTERVENTION') as iv,
                                          max(created_at) as last
                                   from agent_session_event group by session_id),
                             t as (select session_id, count(*) as n, count(*) filter (where role = 'HUMAN') as human,
                                          max(recorded_at) as last
                                   from agent_session_turn group by session_id)
                        select s.public_id, s.agent_id, s.agent_class, s.agent_version, s.state, s.purpose, s.opened_at,
                               s.discarded_at is not null as discarded,
                               greatest(s.last_activity_at, w.last, e.last, t.last) as last,
                               coalesce(w.n, 0) as wire_rows, coalesce(e.n, 0) as events, coalesce(e.iv, 0) as iv,
                               coalesce(t.n, 0) as turns, coalesce(t.human, 0) as human,
                               """ + (searching ? "m.text" : "null::text") + """
                                as found
                        from agent_session s
                        left join w on w.sid = s.public_id
                        left join e on e.session_id = s.id
                        left join t on t.session_id = s.id
                        """ + (searching ? """
                        left join lateral (select x.text from agent_session_turn x where x.session_id = s.id
                                           and x.text ilike ? escape '\\' order by x.sequence limit 1) m on true
                        """ : "") + (where.isEmpty() ? "" : " where " + String.join(" and ", where))
                        + " order by last desc nulls last limit ?",
                (rs, n) -> new WireConversationRow(rs.getString("public_id"), rs.getString("agent_id"),
                        rs.getString("agent_class"), rs.getString("state"), rs.getString("purpose"),
                        consoleChat(rs.getString("agent_version")), rs.getTimestamp("opened_at").toInstant(),
                        instant(rs.getTimestamp("last")), rs.getLong("wire_rows"), rs.getLong("events"),
                        rs.getLong("iv"), rs.getLong("turns"), rs.getLong("human"), rs.getBoolean("discarded"),
                        around(rs.getString("found"), words)),
                leading.toArray());

        // The agents, over every session they hold rather than the page shown.
        var agents = new ArrayList<WireAgentRow>(jdbc.query("""
                        select s.agent_id, bool_or(s.agent_version like 'console/%') as from_the_console,
                               count(*) as sessions, max(s.last_activity_at) as last,
                               coalesce(sum(e.n), 0) as events, coalesce(sum(e.iv), 0) as iv, coalesce(sum(t.n), 0) as turns,
                               coalesce(sum(w.n), 0) as wire_rows
                        from agent_session s
                        left join (select session_id, count(*) as n,
                                          count(*) filter (where event_type = 'INTERVENTION') as iv
                                   from agent_session_event group by session_id) e on e.session_id = s.id
                        left join (select session_id, count(*) as n from agent_session_turn group by session_id) t
                               on t.session_id = s.id
                        left join (select session_public_id as sid, count(*) as n from mcp_exchange
                                   where session_public_id like 'SES-%' group by session_public_id) w
                               on w.sid = s.public_id
                        """ + (narrowed ? " where lower(s.agent_id) = any(?)" : "")
                        + " group by s.agent_id order by max(s.last_activity_at) desc nulls last",
                (rs, n) -> new WireAgentRow(rs.getString("agent_id"), false, rs.getBoolean("from_the_console"),
                        rs.getLong("sessions"), rs.getLong("wire_rows"), rs.getLong("events"), rs.getLong("iv"),
                        rs.getLong("turns"), instant(rs.getTimestamp("last"))),
                narrowed ? new Object[]{reach.array()} : new Object[0]));
        // The agents EdrakQi calls out to over HTTP (Helix, Labeeb as an
        // extractor): no session of theirs, their side is on the wire alone.
        agents.addAll(jdbc.query("""
                        select endpoint_name, count(*) as n, max(occurred_at) as last from mcp_exchange
                        where direction = 'OUTBOUND' and channel = 'HTTP' and endpoint_name is not null
                        """ + (narrowed ? " and lower(endpoint_name) = any(?)" : "")
                        + " group by endpoint_name order by max(occurred_at) desc",
                (rs, n) -> new WireAgentRow(rs.getString("endpoint_name"), true, false, 0L, rs.getLong("n"), 0L, 0L,
                        0L, instant(rs.getTimestamp("last"))),
                narrowed ? new Object[]{reach.array()} : new Object[0]));
        return new WireConversationsRead(List.copyOf(agents), rows);
    }

    /** A few words either side of where {@code words} was found, or null when it was not found in this text. */
    static String around(String text, String words) {
        if (text == null || words == null || words.isBlank()) {
            return null;
        }
        var at = text.toLowerCase(java.util.Locale.ROOT).indexOf(words.toLowerCase(java.util.Locale.ROOT));
        if (at < 0) {
            return null;
        }
        var from = Math.max(0, at - 60);
        var to = Math.min(text.length(), at + words.length() + 60);
        return (from > 0 ? "…" : "") + text.substring(from, to).replaceAll("\\s+", " ").strip()
                + (to < text.length() ? "…" : "");
    }

    // ── the merge, without a database ───────────────────────────────────

    /** Reads a body into maps and lists, or null when it is not JSON. */
    interface Parse extends java.util.function.Function<String, Map<String, Object>> {
    }

    /** Reads a body into whatever JSON value it holds, or null. */
    interface Value extends java.util.function.Function<String, Object> {
    }

    /**
     * The three sources as one conversation, in time order, every line kept;
     * {@link #collapse} counts the bookkeeping afterwards.
     */
    static List<WireDialogueLine> merge(List<Heard> heard, List<Said> said, List<Spoken> spoken,
                                        Parse parse, Value value) {
        return merge(heard, said, spoken, List.of(), parse, value);
    }

    /** The same, with what EdrakQi looked up in its own chat. */
    static List<WireDialogueLine> merge(List<Heard> heard, List<Said> said, List<Spoken> spoken, List<Looked> looked,
                                        Parse parse, Value value) {
        // First, how each event reached the agent: pushed down a stream or as
        // a notification (a frame names its event's sequence), or carried in
        // the answer to a resume or an events read.
        var pushed = new LinkedHashMap<Long, List<Map<String, Object>>>();
        var carried = new LinkedHashMap<Long, List<String>>();
        var frameIds = new java.util.HashSet<String>();
        for (var h : heard) {
            if (isFrame(h)) {
                var asked = parse.apply(h.request());
                var sequence = asked == null ? null : number(asked.get("id"));
                if (sequence != null && !HeardStream.OPENED.equals(h.tool()) && !HeardStream.CLOSED.equals(h.tool())) {
                    var frame = new LinkedHashMap<String, Object>();
                    frame.put("wire", h.id());
                    frame.put("channel", h.channel());
                    frame.put("outcome", h.outcome());
                    if (h.error() != null && !h.error().isBlank()) {
                        frame.put("error", clip(h.error(), SAY_CHARS));
                    }
                    pushed.computeIfAbsent(sequence, k -> new ArrayList<>()).add(frame);
                    frameIds.add(h.id());
                }
            } else if (isInbound(h) && (kindOf(h).equals("RESUME") || kindOf(h).equals("READ"))) {
                for (var sequence : sequencesIn(parse.apply(h.response()))) {
                    // An agent that checks in every hour is handed the same event again and again
                    // (SES-00000885: 288 reconnects); a line links to the first few that carried it.
                    var carriers = carried.computeIfAbsent(sequence, k -> new ArrayList<>());
                    if (carriers.size() < QUIET_LINKS) {
                        carriers.add(h.id());
                    }
                }
            } else if (isInbound(h) && kindOf(h).equals("SYNC")) {
                // A sync's answer carries EdrakQi's turn; its agendaVersion is the EDRAKQI_TURN event's sequence.
                var answer = parse.apply(h.response());
                var turn = answer == null ? null : answer.get("edrakqi");
                var sequence = turn instanceof Map<?, ?> t ? number(t.get("agendaVersion")) : null;
                var carriers = sequence == null ? null : carried.computeIfAbsent(sequence, k -> new ArrayList<>());
                // The same agenda answers sync after sync; a line links to the first few that carried it.
                if (carriers != null && carriers.size() < QUIET_LINKS) {
                    carriers.add(h.id());
                }
            }
        }
        var bySequence = new java.util.HashSet<Long>();
        said.forEach(s -> bySequence.add(s.sequence()));

        var repeats = handedAgain(heard, parse);

        var lines = new ArrayList<Ranked>();
        for (var h : heard) {
            if (isFrame(h)) {
                // A frame is the delivery of an event already in the log; it is
                // said on that event's line. Stream bookkeeping, and a frame
                // whose event is outside this page, are counted.
                var asked = parse.apply(h.request());
                var sequence = asked == null ? null : number(asked.get("id"));
                if (frameIds.contains(h.id()) && sequence != null && bySequence.contains(sequence)) {
                    continue;
                }
                lines.add(new Ranked(quiet(h.at(), isStreamMark(h) ? "STREAM" : "PUSHED", h.id()), 3));
                continue;
            }
            if (!isInbound(h)) {
                lines.add(new Ranked(consult(h, parse, value), 3));
                continue;
            }
            lines.addAll(call(h, parse, value, repeats.contains(h.id())));
        }
        for (var s : said) {
            lines.add(new Ranked(event(s, pushed.getOrDefault(s.sequence(), List.of()),
                    carried.getOrDefault(s.sequence(), List.of())), 2, s.sequence()));
        }
        for (var t : spoken) {
            var facts = new LinkedHashMap<String, Object>();
            facts.put("sequence", t.sequence());
            if (t.speakerFunction() != null) {
                facts.put("speakerFunction", t.speakerFunction());
            }
            facts.put("spokenAt", t.spokenAt().toString());
            var speaker = "HUMAN".equals(t.role()) ? PERSON : t.byEdrakQi() ? EDRAKQI : AGENT;
            lines.add(new Ranked(new WireDialogueLine(t.recordedAt(), speaker, "TURN", t.role(), t.text(), facts,
                    List.of(), null, null), 1, t.sequence()));
        }
        for (var l : looked) {
            lines.add(new Ranked(lookup(l, value), 1));
        }
        lines.sort(Comparator.comparing((Ranked r) -> r.line().at()).thenComparingInt(Ranked::rank)
                .thenComparingLong(Ranked::order));
        return lines.stream().map(Ranked::line).toList();
    }

    /**
     * Counts the bookkeeping: every run of QUIET lines between two lines worth
     * reading becomes one line that says how many of each kind it held. And a
     * context update EdrakQi repeats — the same change, to the same topics,
     * once per governed event — is said once with how many times
     * ({@code times}), as are the pieces of one directive being written: the
     * owner saw 30,832 context updates in a week folded into counts, and a
     * count does not say what changed.
     */
    static List<WireDialogueLine> collapse(List<WireDialogueLine> lines) {
        var out = new ArrayList<WireDialogueLine>();
        var run = new ArrayList<WireDialogueLine>();
        WireDialogueLine said = null;
        for (var line : lines) {
            if (QUIET.equals(line.speaker())) {
                run.add(line);
                continue;
            }
            if (said != null && sameAgain(said, line)) {
                // The quiet between the two stays counted, after the line that now stands for both.
                var merged = again(said, line);
                out.set(out.lastIndexOf(said), merged);
                said = merged;
                continue;
            }
            flush(run, out);
            out.add(line);
            said = line;
        }
        flush(run, out);
        return List.copyOf(out);
    }

    /** Whether {@code next} says again what {@code last} said: the same context change, or the same directive's next piece. */
    private static boolean sameAgain(WireDialogueLine last, WireDialogueLine next) {
        if (!EDRAKQI.equals(last.speaker()) || !EDRAKQI.equals(next.speaker()) || !last.kind().equals(next.kind())) {
            return false;
        }
        if ("CONTEXT".equals(next.kind())) {
            return java.util.Objects.equals(last.subject(), next.subject())
                    && java.util.Objects.equals(last.text(), next.text())
                    && java.util.Objects.equals(changeOf(last), changeOf(next));
        }
        if ("DELTA".equals(next.kind())) {
            return java.util.Objects.equals(last.facts().get("compose"), next.facts().get("compose"));
        }
        return false;
    }

    /** What a context line says changed, without how it was delivered. */
    private static List<Object> changeOf(WireDialogueLine line) {
        var f = line.facts();
        return java.util.Arrays.asList(f.get("change"), f.get("topics"), f.get("keys"));
    }

    /** One line for both: the first's moment, the last's delivery, how many times, every wire row (to the cap). */
    private static WireDialogueLine again(WireDialogueLine last, WireDialogueLine next) {
        var facts = new LinkedHashMap<String, Object>(last.facts());
        var times = number(facts.get("times"));
        facts.put("times", (times == null ? 1L : times) + 1L);
        var from = number(facts.getOrDefault("fromSequence", facts.get("sequence")));
        facts.put("fromSequence", from);
        facts.put("toSequence", next.facts().get("sequence"));
        // How far each got, counted; the line's own delivery is the latest's.
        @SuppressWarnings("unchecked")
        var stages = facts.get("deliveries") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Long>) m) : new LinkedHashMap<String, Long>();
        if (stages.isEmpty() && last.facts().get("delivery") != null) {
            stages.put(String.valueOf(last.facts().get("delivery")), 1L);
        }
        if (next.facts().get("delivery") != null) {
            stages.merge(String.valueOf(next.facts().get("delivery")), 1L, Long::sum);
        }
        if (!stages.isEmpty()) {
            facts.put("deliveries", stages);
        }
        for (var key : List.of("delivery", "receivedBy", "failedBecause", "acknowledgedAt", "acknowledgedBy",
                "requiresAck", "pushed", "carriedIn", "replays")) {
            facts.remove(key);
            if (next.facts().containsKey(key)) {
                facts.put(key, next.facts().get(key));
            }
        }
        var wire = new ArrayList<>(last.wire());
        for (var id : next.wire()) {
            if (wire.size() < QUIET_LINKS && !wire.contains(id)) {
                wire.add(id);
            }
        }
        // A directive's pieces are joined as written: a space at a piece's edge is part of the text.
        var joined = (last.text() == null ? "" : last.text()) + (next.text() == null ? "" : next.text());
        var text = "DELTA".equals(next.kind())
                ? (joined.length() > 4_000 ? clip(joined, 4_000) : joined)
                : last.text();
        return new WireDialogueLine(last.at(), last.speaker(), last.kind(), last.subject(), text, facts,
                List.copyOf(wire), null, next.at());
    }

    private static void flush(List<WireDialogueLine> run, List<WireDialogueLine> out) {
        if (run.isEmpty()) {
            return;
        }
        var counts = new LinkedHashMap<String, Long>();
        var controls = new LinkedHashMap<String, Long>();
        var wire = new ArrayList<String>();
        Long first = null;
        Long last = null;
        for (var q : run) {
            counts.merge(q.kind(), 1L, Long::sum);
            if ("SESSION_CONTROL".equals(q.kind()) && q.subject() != null) {
                // Routine control stays counted, and says which: a reader can open it.
                controls.merge(q.subject(), 1L, Long::sum);
            }
            for (var id : q.wire()) {
                if (wire.size() < QUIET_LINKS) {
                    wire.add(id);
                }
            }
            var sequence = q.facts() == null ? null : number(q.facts().get("sequence"));
            if (sequence != null) {
                first = first == null ? sequence : Math.min(first, sequence);
                last = last == null ? sequence : Math.max(last, sequence);
            }
        }
        var facts = new LinkedHashMap<String, Object>();
        facts.put("count", (long) run.size());
        if (first != null) {
            facts.put("fromSequence", first);
            facts.put("toSequence", last);
        }
        if (!controls.isEmpty()) {
            facts.put("controls", controls);
        }
        out.add(new WireDialogueLine(run.getFirst().at(), QUIET, QUIET, null, null, facts, List.copyOf(wire),
                counts, run.getLast().at()));
        run.clear();
    }

    /**
     * A line and where it sorts among lines of the same instant: the call, the
     * turns, what EdrakQi said, its answer — and, among turns or events of one
     * instant (a batch synced in one call), by their sequence, since the sources
     * are read newest first.
     */
    private record Ranked(WireDialogueLine line, int rank, long order) {
        Ranked(WireDialogueLine line, int rank) {
            this(line, rank, 0L);
        }
    }

    /**
     * The reconnects and event reads, by wire row, that handed the agent only
     * what an earlier call on this page had already handed it: a check-in with
     * nothing new. An agent that reconnects every hour while an event it has not
     * acknowledged stays on the log is handed that event every time (Labeeb on
     * SES-00000885, from 24 October 2026: a resume and a read each hour, each
     * carrying build request BLD-00000003 again). The first call that carried it
     * stays a line; the rest are counted. The event's own line still says it
     * awaits an acknowledgement.
     */
    static java.util.Set<String> handedAgain(List<Heard> heard, Parse parse) {
        var inOrder = heard.stream()
                .filter(h -> isInbound(h) && "ANSWERED".equals(h.outcome())
                        && (kindOf(h).equals("RESUME") || kindOf(h).equals("READ")))
                .sorted(Comparator.comparing(Heard::at))
                .toList();
        var handed = new java.util.HashSet<Long>();
        var again = new java.util.HashSet<String>();
        for (var h : inOrder) {
            var sequences = sequencesIn(parse.apply(h.response()));
            if (!sequences.isEmpty() && handed.containsAll(sequences)) {
                again.add(h.id());
            }
            handed.addAll(sequences);
        }
        return again;
    }

    /** An agent's call: the ask, and, when there is something to say, EdrakQi's answer or refusal. */
    private static List<Ranked> call(Heard h, Parse parse, Value value, boolean handedAgain) {
        var out = new ArrayList<Ranked>();
        var kind = kindOf(h);
        var asked = arguments(parse.apply(h.request()));
        var answer = parse.apply(h.response());
        var refused = !"ANSWERED".equals(h.outcome());
        var began = h.at().minusMillis(Math.max(0L, h.durationMs()));
        var facts = new LinkedHashMap<String, Object>();
        facts.put("channel", h.channel());
        if (h.status() != null) {
            facts.put("status", h.status());
        }
        String text = null;
        var noise = false;
        switch (kind) {
            case "SYNC" -> {
                var turns = asked == null ? null : asked.get("turns");
                facts.put("turns", turns instanceof List<?> l ? l.size() : 0);
                var recorded = answer == null ? null : number(answer.get("recorded"));
                if (recorded != null) {
                    facts.put("recorded", recorded);
                }
                var sessions = asked == null ? null : asked.get("sessions");
                if (sessions instanceof List<?> l) {
                    facts.put("sessions", l.size());
                }
                noise = !refused && recorded != null && recorded == 0L;
            }
            case "RESUME" -> {
                var missed = sequencesIn(answer);
                facts.put("missed", missed.size());
                if (asked != null && asked.get("lastAckSequence") != null) {
                    facts.put("lastAck", asked.get("lastAckSequence"));
                }
                var changed = answer != null && Boolean.TRUE.equals(answer.get("contextChanged"));
                facts.put("contextChanged", changed);
                noise = !refused && (missed.isEmpty() || handedAgain) && !changed;
            }
            case "READ" -> {
                var read = sequencesIn(answer);
                facts.put("events", read.size());
                noise = !refused && (read.isEmpty() || handedAgain);
            }
            case "ACK" -> {
                var upTo = asked == null ? null : asked.get("sequence");
                if (upTo != null) {
                    facts.put("upTo", upTo);
                }
            }
            case "REFRESH" -> noise = !refused;
            // OPEN, CLOSE and every other tool: what was asked, in its words.
            default -> text = ask(asked);
        }
        if (noise) {
            out.add(new Ranked(quiet(began, kind, h.id()), 0));
            return out;
        }
        out.add(new Ranked(new WireDialogueLine(began, AGENT, kind, h.tool(), clip(text, ASK_CHARS), facts,
                List.of(h.id()), null, null), 0));
        if (refused) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("outcome", h.outcome());
            if (h.truncated()) {
                detail.put("truncated", true);
            }
            out.add(new Ranked(new WireDialogueLine(h.at(), EDRAKQI, "REFUSAL", h.tool(),
                    clip(why(h.error(), answer, value.apply(h.response()), h.response()), SAY_CHARS),
                    detail, List.of(h.id()), null, null), 4));
        } else if (!kind.equals("REFRESH")) {
            // Every answer is EdrakQi speaking: what it did, said in a summary
            // the console words; its prose, as it said it; the whole body one
            // click away on the row this line names.
            var whole = value.apply(h.response());
            var detail = new LinkedHashMap<String, Object>();
            var summary = WireAnswerSummary.of(h.tool(), kind, whole, h.response());
            if (summary != null) {
                detail.put("summary", summary);
                if (summary.get("ref") != null) {
                    detail.put("ref", summary.get("ref"));
                }
            }
            if (h.truncated()) {
                detail.put("truncated", true);
            }
            var line = answer != null ? first(answer, WireAnswerSummary.PROSE_KEYS)
                    : whole instanceof String s ? s : null;
            out.add(new Ranked(new WireDialogueLine(h.at(), EDRAKQI, "ANSWER", h.tool(), clip(line, SAY_CHARS),
                    detail, List.of(h.id()), null, null), 4));
        }
        return out;
    }

    /**
     * Why EdrakQi refused, always in words: the wire's error, the reason the
     * answer gave, the answer itself when it is prose, or the body as it was
     * stored — never the names of the fields it carried.
     */
    static String why(String error, Map<String, Object> answer, Object whole, String raw) {
        if (error != null && !error.isBlank()) {
            return error;
        }
        if (answer != null) {
            var found = first(answer, WHY_KEYS);
            if (found != null) {
                return found;
            }
            if (answer.get("error") instanceof Map<?, ?> nested) {
                @SuppressWarnings("unchecked")
                var inner = (Map<String, Object>) nested;
                found = first(inner, WHY_KEYS);
                if (found != null) {
                    return found;
                }
            }
        }
        if (whole instanceof String s && !s.isBlank()) {
            return s;
        }
        return raw == null || raw.isBlank() ? null : raw;
    }

    /**
     * A tool EdrakQi called in its own chat: one line of EdrakQi's, what it
     * asked and what came back (or why it was refused), redacted by the
     * wire's own rule before it is served, and the answer carried for the
     * reader to open — these calls have no wire row to open instead.
     */
    static WireDialogueLine lookup(Looked l, Value value) {
        var input = l.input() == null ? Map.<String, Object>of() : WireTap.withoutSecrets(l.input());
        var answer = l.answer() == null ? null : WireTap.withoutSecrets(l.answer());
        var whole = value.apply(answer);
        var facts = new LinkedHashMap<String, Object>();
        facts.put("channel", "CHAT");
        if (l.refused()) {
            facts.put("refused", true);
            @SuppressWarnings("unchecked")
            var asMap = whole instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
            facts.put("reason", clip(why(null, asMap, whole, answer), SAY_CHARS));
        } else {
            var summary = WireAnswerSummary.of(l.tool(), "TOOL", whole, answer);
            if (summary != null) {
                facts.put("summary", summary);
            }
        }
        if (!input.isEmpty() && String.valueOf(input).length() <= ASK_SHOWN) {
            facts.put("asked", input);
        }
        if (answer != null) {
            facts.put("body", clip(answer, BODY_SHOWN));
        }
        return new WireDialogueLine(l.at(), EDRAKQI, "LOOKUP", l.tool(), clip(ask(input), ASK_CHARS), facts,
                List.of(), null, null);
    }

    /** A call EdrakQi made of another agent (Helix, an MCP consult): what it asked, and what came back. */
    private static WireDialogueLine consult(Heard h, Parse parse, Value value) {
        var facts = new LinkedHashMap<String, Object>();
        facts.put("channel", h.channel());
        facts.put("outcome", h.outcome());
        if (h.endpoint() != null) {
            facts.put("to", h.endpoint());
        }
        var answer = parse.apply(h.response());
        var back = answer != null ? say(answer) : null;
        if (back == null && h.response() != null && !h.response().isBlank()) {
            back = h.response();
        }
        if (back != null) {
            facts.put("answer", clip(back, SAY_CHARS));
        }
        if (h.error() != null) {
            facts.put("error", clip(h.error(), SAY_CHARS));
        }
        return new WireDialogueLine(h.at().minusMillis(Math.max(0L, h.durationMs())), EDRAKQI, "CONSULT", h.tool(),
                clip(ask(arguments(parse.apply(h.request()))), ASK_CHARS), facts, List.of(h.id()), null, null);
    }

    /** One event in the session's log, with how it reached the agent. */
    private static WireDialogueLine event(Said s, List<Map<String, Object>> pushed, List<String> carried) {
        var p = s.payload() == null ? Map.<String, Object>of() : s.payload();
        var facts = new LinkedHashMap<String, Object>();
        facts.put("sequence", s.sequence());
        var wire = new ArrayList<String>();
        if (!pushed.isEmpty()) {
            facts.put("pushed", pushed);
            pushed.forEach(f -> wire.add(String.valueOf(f.get("wire"))));
        }
        if (!carried.isEmpty()) {
            facts.put("carriedIn", carried);
            wire.addAll(carried);
        }
        if (s.requiresAck()) {
            facts.put("requiresAck", true);
        }
        if (s.acknowledgedAt() != null) {
            facts.put("acknowledgedAt", s.acknowledgedAt().toString());
            if (s.acknowledgedBy() != null) {
                facts.put("acknowledgedBy", s.acknowledgedBy());
            }
        }
        if (s.replays() > 0) {
            facts.put("replays", s.replays());
        }
        delivery(s, pushed, carried, facts);
        var type = s.type() == null ? "" : s.type();
        switch (type) {
            case "INTERVENTION" -> {
                facts.put("priority", p.get("priority"));
                if (p.get("requiredAction") instanceof Map<?, ?> ra && ra.get("actionType") != null
                        && !"NONE".equals(ra.get("actionType"))) {
                    facts.put("asks", String.valueOf(ra.get("actionType")));
                }
                if (Boolean.TRUE.equals(p.get("blocksProgress"))) {
                    facts.put("blocks", true);
                }
                if (p.get("institutionalContext") instanceof Map<?, ?> ic && ic.get("knowledgeRefs") instanceof List<?> refs
                        && !refs.isEmpty()) {
                    facts.put("refs", refs.stream().limit(8).map(String::valueOf).toList());
                }
                if (p.get("detail") instanceof Map<?, ?> detail) {
                    var negotiation = detail.get("negotiation");
                    if (negotiation == null) {
                        negotiation = detail.get("negotiationRef");
                    }
                    if (negotiation != null) {
                        facts.put("negotiation", String.valueOf(negotiation));
                    }
                    if (detail.get("round") != null) {
                        facts.put("round", detail.get("round"));
                    }
                }
                return new WireDialogueLine(s.at(), EDRAKQI, "INTERVENTION", str(p.get("type")),
                        clip(str(p.get("message")), 2_000), facts, List.copyOf(wire), null, null);
            }
            case "GOVERNANCE_ACTION", "EXTERNAL_GOVERNANCE_NOTICE" -> {
                if (p.get("publicId") != null) {
                    facts.put("ref", String.valueOf(p.get("publicId")));
                }
                if (p.get("state") != null) {
                    facts.put("state", String.valueOf(p.get("state")));
                }
                if (p.get("sourceSession") != null && !"".equals(p.get("sourceSession"))) {
                    facts.put("sourceSession", String.valueOf(p.get("sourceSession")));
                }
                return new WireDialogueLine(s.at(), EDRAKQI, type, str(p.get("action")),
                        clip(first(p, SAY_KEYS), SAY_CHARS), facts, List.copyOf(wire), null, null);
            }
            case "SESSION_CONTROL" -> {
                // A discard closes too (V111); the line says which close it was.
                var control = Boolean.TRUE.equals(p.get("discarded")) ? "DISCARDED" : str(p.get("control"));
                if (!CONTROL_WORTH_SAYING.contains(control)) {
                    return new WireDialogueLine(s.at(), QUIET, "SESSION_CONTROL", control, null, facts,
                            List.copyOf(wire), null, null);
                }
                return new WireDialogueLine(s.at(), EDRAKQI, "CONTROL", control,
                        clip(first(p, List.of("reason", "closeReason", "note")), SAY_CHARS), facts,
                        List.copyOf(wire), null, null);
            }
            case "CONTEXT_UPDATE" -> {
                // What changed: a governed change (its object, what happened to
                // it, the topics it touched), or the keys the agent's own patch set.
                if (p.get("change") instanceof Map<?, ?> change) {
                    var said = new LinkedHashMap<String, Object>();
                    for (var key : List.of("eventType", "objectType", "publicId", "version")) {
                        if (change.get(key) != null) {
                            said.put(key, change.get(key));
                        }
                    }
                    facts.put("change", said);
                }
                if (p.get("topics") instanceof List<?> topics && !topics.isEmpty()) {
                    facts.put("topics", topics.stream().limit(8).map(String::valueOf).toList());
                }
                if (p.get("keys") instanceof List<?> keys && !keys.isEmpty()) {
                    facts.put("keys", keys.stream().limit(8).map(String::valueOf).toList());
                }
                return new WireDialogueLine(s.at(), EDRAKQI, "CONTEXT", type, null, facts, List.copyOf(wire), null,
                        null);
            }
            case "EDRAKQI_TURN" -> {
                // EdrakQi's turn in a sync's answer (owner, 19 October 2026): what it said to the agent, and the
                // moves it directed, by kind. Written only when the agenda changed.
                if (p.get("moves") instanceof List<?> moves && !moves.isEmpty()) {
                    facts.put("moves", moves.stream().filter(m -> m instanceof Map<?, ?>)
                            .map(m -> String.valueOf(((Map<?, ?>) m).get("kind"))).limit(3).toList());
                }
                if (p.get("guardrail") != null) {
                    facts.put("guardrail", String.valueOf(p.get("guardrail")));
                }
                if (p.get("language") != null) {
                    facts.put("language", String.valueOf(p.get("language")));
                }
                return new WireDialogueLine(s.at(), EDRAKQI, "NEXT_MOVE", type, clip(str(p.get("say")), 2_000), facts,
                        List.copyOf(wire), null, null);
            }
            case "DIRECTIVE_DELTA" -> {
                // A piece of a directive as it is written; the pieces of one are said as one line.
                if (p.get("compose") != null) {
                    facts.put("compose", String.valueOf(p.get("compose")));
                }
                return new WireDialogueLine(s.at(), EDRAKQI, "DELTA", type, str(p.get("delta")), facts,
                        List.copyOf(wire), null, null);
            }
            default -> {
                return new WireDialogueLine(s.at(), EDRAKQI, "EVENT", type,
                        clip(first(p, List.of("say", "intent", "message", "text", "reason", "summary", "cue", "note")),
                                SAY_CHARS), facts, List.copyOf(wire), null, null);
            }
        }
    }

    /**
     * Says how far one event got ({@code delivery}), and on what evidence
     * ({@code receivedBy}: the acknowledgement's way, CARRIED in an answer on
     * this page, or REPLAYED by a resume whose row is not on it), or why its
     * live push failed ({@code failedBecause}, the wire's reason).
     */
    static void delivery(Said s, List<Map<String, Object>> pushed, List<String> carried, Map<String, Object> facts) {
        if (s.acknowledgedAt() != null) {
            facts.put("delivery", RECEIVED);
            facts.put("receivedBy", s.acknowledgedBy() != null ? s.acknowledgedBy() : "ACK");
            return;
        }
        if (!carried.isEmpty()) {
            facts.put("delivery", RECEIVED);
            facts.put("receivedBy", "CARRIED");
            return;
        }
        // replay_count moves only when a resume's answer carried the event.
        if (s.replays() > 0) {
            facts.put("delivery", RECEIVED);
            facts.put("receivedBy", "REPLAYED");
            return;
        }
        if (pushed.stream().anyMatch(f -> "ANSWERED".equals(f.get("outcome")))) {
            facts.put("delivery", SENT);
            return;
        }
        if (!pushed.isEmpty()) {
            facts.put("delivery", FAILED);
            var why = pushed.getLast().get("error");
            if (why != null) {
                facts.put("failedBecause", why);
            }
            return;
        }
        facts.put("delivery", WAITING);
    }

    private static WireDialogueLine quiet(Instant at, String kind, String wireId) {
        return new WireDialogueLine(at, QUIET, kind, null, null, null, wireId == null ? List.of() : List.of(wireId),
                null, null);
    }

    // ── reading a row ───────────────────────────────────────────────────

    static boolean isInbound(Heard h) {
        return "INBOUND".equals(h.direction());
    }

    /** A frame EdrakQi pushed: down a stream, or as an MCP notification, or the stream's own open and close. */
    static boolean isFrame(Heard h) {
        if (isInbound(h)) {
            return false;
        }
        return "SSE".equals(h.channel()) || isStreamMark(h)
                || ("MCP".equals(h.channel()) && h.endpoint() != null && h.endpoint().startsWith("notifications/"));
    }

    private static boolean isStreamMark(Heard h) {
        return HeardStream.OPENED.equals(h.tool()) || HeardStream.CLOSED.equals(h.tool());
    }

    /**
     * What an agent's call was, by its tool or route: MCP names the tool,
     * REST the method and route template.
     */
    static String kindOf(Heard h) {
        var tool = h.tool() == null ? "" : h.tool().toLowerCase(Locale.ROOT);
        if (tool.contains("relationship_sync") || (tool.startsWith("post ") && tool.endsWith("/turns"))) {
            return "SYNC";
        }
        if (tool.contains("relationship_resume") || (tool.startsWith("post ") && tool.endsWith("/resume"))) {
            return "RESUME";
        }
        if (tool.contains("relationship_open")) {
            return "OPEN";
        }
        if (tool.contains("relationship_close") || (tool.startsWith("post ") && tool.endsWith("/close"))) {
            return "CLOSE";
        }
        if (tool.contains("intervention_acknowledge") || (tool.startsWith("post ") && tool.endsWith("/ack"))) {
            return "ACK";
        }
        if (tool.contains("session_events") || (tool.startsWith("get ") && tool.endsWith("/events"))) {
            return "READ";
        }
        if (tool.contains("context_refresh")) {
            return "REFRESH";
        }
        return "TOOL";
    }

    /** A call's arguments: the MCP arguments, or a REST call's body. */
    private static Map<String, Object> arguments(Map<String, Object> request) {
        if (request == null) {
            return null;
        }
        if (request.containsKey("method") && request.get("body") instanceof Map<?, ?> body) {
            @SuppressWarnings("unchecked")
            var asMap = (Map<String, Object>) body;
            return asMap;
        }
        return request;
    }

    /** What a call asked, in the words it was asked in, or the names of what it carried. */
    private static String ask(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return null;
        }
        var found = first(args, ASK_KEYS);
        if (found != null) {
            return found;
        }
        var names = args.keySet().stream().filter(k -> !"sessionId".equals(k)).limit(6).toList();
        return names.isEmpty() ? null : String.join(", ", names);
    }

    /** An answer's one line: its note or message, or what state it left; null when it says neither. */
    private static String say(Map<String, Object> answer) {
        return first(answer, SAY_KEYS);
    }

    private static String first(Map<String, Object> from, List<String> keys) {
        for (var key : keys) {
            var v = from.get(key);
            if (v instanceof String s && !s.isBlank()) {
                return s.strip();
            }
        }
        return null;
    }

    /** The sequences a resume's missedEvents or an events read carried. */
    static List<Long> sequencesIn(Map<String, Object> answer) {
        if (answer == null) {
            return List.of();
        }
        var out = new ArrayList<Long>();
        for (var key : List.of("missedEvents", "events")) {
            if (answer.get(key) instanceof List<?> list) {
                for (var item : list) {
                    if (item instanceof Map<?, ?> m) {
                        var sequence = number(m.get("sequence"));
                        if (sequence != null) {
                            out.add(sequence);
                        }
                    }
                }
            }
        }
        return out;
    }

    static Long number(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s) {
            try {
                return Long.parseLong(s.strip());
            } catch (NumberFormatException notANumber) {
                return null;
            }
        }
        return null;
    }

    static String clip(String s, int most) {
        if (s == null) {
            return null;
        }
        var flat = s.strip();
        if (flat.length() <= most) {
            return flat;
        }
        // Never split a surrogate pair: a half character is not a character.
        var end = Character.isHighSurrogate(flat.charAt(most - 2)) ? most - 2 : most - 1;
        return flat.substring(0, end) + "…";
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static Instant later(Instant a, Instant b) {
        return a == null || b.isAfter(a) ? b : a;
    }

    private static Instant instant(java.sql.Timestamp at) {
        return at == null ? null : at.toInstant();
    }

    /** The console's own chat with a person (ADR-073 leaves it out): its credential's version says so. */
    static boolean consoleChat(String agentVersion) {
        return agentVersion != null && agentVersion.startsWith("console/");
    }

    /**
     * A chat EdrakQi itself holds: with a person at the console
     * ({@code console/}), or with an agent through the chat API
     * ({@code conversation/}). Its turns include EdrakQi's own words, and its
     * tool calls are in the chat's record rather than on the wire.
     */
    static boolean edrakQiChat(String agentVersion) {
        return consoleChat(agentVersion) || (agentVersion != null && agentVersion.startsWith("conversation/"));
    }

    /** A JSON object body as maps and lists; null when it is not one, or cannot be read. */
    @SuppressWarnings("unchecked")
    Map<String, Object> map(String body) {
        return value(body) instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    Object value(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        var trimmed = body.strip();
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) {
            return trimmed;
        }
        try {
            return json.readValue(trimmed, Object.class);
        } catch (RuntimeException notJson) {
            // A body cut at the read limit, or text that only looks like JSON:
            // the line goes without what it said, and the row is still linked.
            return null;
        }
    }
}
