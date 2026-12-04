package com.isc.edrak.wire;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The wire: every exchange, as it happened.
 *
 * <p>Ammar asked for what a packet capture gives — not a summary of what was
 * decided but what was asked and what came back, for every agent that talks to
 * EdrakQi. This serves it.
 *
 * <p>Reading only, and a person's reading, for the same reason the
 * conversation surfaces are and more strongly: a capture holds the governed
 * content of both sides of every exchange, which is a sharper instrument than
 * any single conversation. Every read crosses a principal boundary by
 * definition, so every read is recorded, and a read that cannot be recorded is
 * not served.
 *
 * <p>A validator reads all of it. Since ADR-092 a person given the wire of
 * named agents reads too, and only their rows ({@link WireAccess}): the list
 * and its counts, the tail, one exchange, one session's rows. An exchange
 * outside their agents answers as a missing one does, so the answer does not
 * tell them it exists.
 *
 * <p>There is no write verb here and there will not be one. A capture that can
 * be edited is not evidence.
 *
 * <p>Every channel the wire hears is read here (ADR-073): each line says
 * whether it was an MCP call, a REST call, a frame pushed down a stream or an
 * HTTP exchange EdrakQi started, and one session's conversation reads whole,
 * every channel interleaved by time.
 *
 * <p>Served at {@code /api/v1/wire}; the console's route is kept as an alias on
 * the same handler, under the same rule.
 */
@RestController
@RequestMapping({"/api/v1/wire", "/api/v1/console/wire"})
public class WireController {

    /** One screen of traffic. A capture is read newest-first and paged, never all at once. */
    private static final int MOST = 200;

    /** Half an hour, as the other streams use; the browser reconnects. */
    private static final long WATCH_TIMEOUT_MS = 30L * 60L * 1000L;

    private final JdbcTemplate jdbc;
    private final WireTap tap;
    private final WireLive live;
    private final WireRecorder recorder;
    private final AuditService audit;
    private final CallerIdentityResolver callerResolver;
    private final WireAccess access;

    public WireController(JdbcTemplate jdbc, WireTap tap, WireLive live, WireRecorder recorder, AuditService audit,
                          CallerIdentityResolver callerResolver, WireAccess access) {
        this.jdbc = jdbc;
        this.tap = tap;
        this.live = live;
        this.recorder = recorder;
        this.audit = audit;
        this.callerResolver = callerResolver;
        this.access = access;
    }

    /**
     * The wire from here on, as it happens.
     *
     * <p>Lines only, never bodies: a packet list is scanned and then one row is
     * opened, and streaming every payload to every open tab would send
     * megabytes a second to a browser nobody is reading. The filter is applied
     * server-side so a watcher is not sent what it did not ask for.
     *
     * <p>No replay. The list endpoint is the record and this is the tail; a
     * reader opens the list, then follows. Replaying here would duplicate rows
     * the reader already has with no sequence to deduplicate on, the capture
     * being keyed by time rather than by a per-stream counter.
     */
    @GetMapping(value = "/watch", produces = "text/event-stream")
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter watch(
            @RequestParam(required = false) String agent,
            @RequestParam(required = false) String tool,
            @RequestParam(required = false) String session,
            @RequestParam(required = false) Boolean failed,
            @RequestParam(required = false) String channel) {
        var reader = reader(callerResolver, access);
        var heardOn = channel(channel);
        audit.recordRead(reader.caller(), "WIRE_WATCHED", "MCP_EXCHANGE", null, null, null, reader.reach().detail(
                Map.of("agent", agent == null ? "" : agent, "tool", tool == null ? "" : tool,
                        "session", session == null ? "" : session,
                        "failedOnly", Boolean.TRUE.equals(failed), "channel", heardOn == null ? "" : heardOn)));
        // The reach rides with the filter: a holder's tail is their agents' rows
        // whatever they filter by, and the stream is ended when the grant changes.
        return live.open(new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(WATCH_TIMEOUT_MS),
                new WireLive.Filter(agent, tool, session, Boolean.TRUE.equals(failed), heardOn,
                        reader.reach().everything() ? null : reader.reach()),
                reader.reach().grantId() == null ? null : reader.caller().subject());
    }

    /**
     * The capture, newest first.
     *
     * @param agent   only this party's traffic: the agent that called, or the
     *                endpoint EdrakQi consulted (Helix, LabeebLLM), any case
     * @param tool    only this tool
     * @param session only this conversation
     * @param failed  only refusals and failures — the question a person
     *                actually arrives with is usually "what went wrong"
     * @param channel only what was heard on this channel: MCP, REST, SSE or HTTP
     * @param before  page back from an instant, so paging cannot miss a row
     *                that arrived while reading
     */
    @GetMapping
    public WireCapture all(@RequestParam(required = false) String agent,
                       @RequestParam(required = false) String tool,
                       @RequestParam(required = false) String session,
                       @RequestParam(required = false) Boolean failed,
                       @RequestParam(required = false) String channel,
                       @RequestParam(required = false) String before,
                       @RequestParam(defaultValue = "100") int limit) {
        var reader = reader(callerResolver, access);
        var heardOn = channel(channel);
        var where = new StringBuilder("where 1 = 1");
        var args = new java.util.ArrayList<Object>();
        // What they may read first, then what they asked for: an agent filter
        // outside a holder's agents narrows to nothing, never widens.
        within(reader.reach(), where, args);
        if (heardOn != null) {
            where.append(" and channel = ?");
            args.add(heardOn);
        }
        if (agent != null && !agent.isBlank()) {
            // The party, on either side: the agent that called, or the one
            // EdrakQi consulted. A consult of Helix is recorded under the
            // internal caller (edrakqi-enrichment) with Helix as the endpoint,
            // so matching agent_id alone found nothing for "helix" (20 Oct
            // 2026). Case-insensitive, as the reader types a name.
            where.append(" and (lower(agent_id) = lower(?) or lower(endpoint_name) = lower(?))");
            args.add(agent.trim());
            args.add(agent.trim());
        }
        if (tool != null && !tool.isBlank()) {
            where.append(" and tool_name = ?");
            args.add(tool.trim());
        }
        if (session != null && !session.isBlank()) {
            where.append(" and session_public_id = ?");
            args.add(session.trim());
        }
        if (Boolean.TRUE.equals(failed)) {
            where.append(" and outcome <> 'ANSWERED'");
        }
        if (before != null && !before.isBlank()) {
            where.append(" and occurred_at < ?");
            args.add(java.sql.Timestamp.from(Instant.parse(before.trim())));
        }
        var capped = Math.max(1, Math.min(limit, MOST));
        args.add(capped);
        var rows = jdbc.query("select " + LINE_COLUMNS + " from mcp_exchange "
                        + where + " order by occurred_at desc limit ?",
                (rs, n) -> line(rs), args.toArray());
        audit.recordRead(reader.caller(), "WIRE_READ", "MCP_EXCHANGE", null, null, null, reader.reach().detail(
                Map.of("rows", rows.size(), "agent", agent == null ? "" : agent,
                        "tool", tool == null ? "" : tool, "session", session == null ? "" : session,
                        "channel", heardOn == null ? "" : heardOn)));
        return new WireCapture(tap.enabled(), rows, counts(reader.reach()), live.watchers(), tap.keepChars(),
                recorder.gaps());
    }

    /**
     * One conversation, whole: everything said in one session on every channel
     * — the tool calls an agent made over MCP, its REST calls, the frames
     * EdrakQi pushed down its streams, and the consults EdrakQi made on its
     * behalf — interleaved in the order it happened, oldest first, with both
     * bodies of every exchange.
     *
     * <p>The packet list answers "what is happening"; this answers the
     * question the owner asked on 17 October 2026, which is what was said
     * between EdrakQi and an agent, on all levels. It is read forward because
     * a conversation is, and paged by a cursor of time and id because rows
     * written in the same microsecond must neither repeat nor go missing at a
     * page's edge.
     *
     * @param sessionRef the conversation's public id, SES-…
     * @param after      continue after this instant (the previous page's {@code next.after})
     * @param afterId    and after this exchange at that instant (the previous page's {@code next.afterId})
     */
    @GetMapping("/sessions/{sessionRef}")
    public WireConversation conversation(@PathVariable String sessionRef,
                                         @RequestParam(required = false) String channel,
                                         @RequestParam(required = false) String after,
                                         @RequestParam(required = false) String afterId,
                                         @RequestParam(defaultValue = "100") int limit) {
        var reader = reader(callerResolver, access);
        var session = sessionRef == null ? "" : sessionRef.trim();
        if (session.isEmpty() || session.length() > 64) {
            throw new IllegalArgumentException("A conversation on the wire is named by its session's public id, "
                    + "such as SES-00000581.");
        }
        var heardOn = channel(channel);
        var where = new StringBuilder("where session_public_id = ?");
        var args = new java.util.ArrayList<Object>();
        args.add(session);
        // A holder reads the rows of their agents in it, and no other: a
        // session Labeeb and Helix both spoke in reads as Labeeb's part alone.
        within(reader.reach(), where, args);
        if (heardOn != null) {
            where.append(" and channel = ?");
            args.add(heardOn);
        }
        if (after != null && !after.isBlank()) {
            var at = java.sql.Timestamp.from(Instant.parse(after.trim()));
            if (afterId != null && !afterId.isBlank()) {
                where.append(" and (occurred_at, id) > (?, ?)");
                args.add(at);
                args.add(UUID.fromString(afterId.trim()));
            } else {
                where.append(" and occurred_at > ?");
                args.add(at);
            }
        }
        var capped = Math.max(1, Math.min(limit, MOST));
        // One more than asked, to know whether there is a next page without
        // a second count over a session that may hold thousands of rows.
        args.add(capped + 1);
        var found = jdbc.query("select " + LINE_COLUMNS + ", request_body::text as request_body, response_body "
                        + "from mcp_exchange " + where + " order by occurred_at, id limit ?",
                (rs, n) -> new WireExchange(line(rs), rs.getString("request_body"), rs.getString("response_body")),
                args.toArray());
        var more = found.size() > capped;
        var exchanges = more ? found.subList(0, capped) : found;
        var last = exchanges.isEmpty() ? null : exchanges.getLast().line();
        var channels = new java.util.TreeMap<String, Long>();
        exchanges.forEach(x -> channels.merge(x.line().channel(), 1L, Long::sum));
        audit.recordRead(reader.caller(), "WIRE_READ", "MCP_EXCHANGE", null,
                // object_public_id is varchar(32); a session id fits, anything
                // longer is named in the detail only — see one() for why.
                session.length() <= 32 ? session : null, null,
                reader.reach().detail(Map.of("conversation", session, "rows", exchanges.size(),
                        "channel", heardOn == null ? "" : heardOn)));
        return new WireConversation(session, List.copyOf(exchanges), channels,
                more && last != null ? new WirePage(last.at(), last.id()) : null, tap.keepChars());
    }

    /** One exchange, with both bodies. */
    @GetMapping("/{id}")
    public WireExchange one(@PathVariable String id) {
        var reader = reader(callerResolver, access);
        var where = new StringBuilder("where id = ?");
        var args = new java.util.ArrayList<Object>();
        args.add(UUID.fromString(id));
        within(reader.reach(), where, args);
        var found = jdbc.query("select " + LINE_COLUMNS + ", request_body::text as request_body, response_body "
                        + "from mcp_exchange " + where,
                (rs, n) -> new WireExchange(line(rs), rs.getString("request_body"), rs.getString("response_body")),
                args.toArray());
        // Outside a holder's agents it answers exactly as a missing one does:
        // a different answer would tell them the exchange exists.
        if (found.isEmpty()) {
            throw new ExchangeNotOnTheWireException(id);
        }
        // The uuid goes in object_id and NOWHERE else. object_public_id is
        // varchar(32), sized for a public id like SES-00000581, and a 36-char
        // uuid overflows it — which made the audit insert fail, and because a
        // read that cannot be audited is not served, every click on a row came
        // back 409. The rule behaved exactly as intended; the value was wrong.
        // A wire row has no public id, so none is claimed.
        audit.recordRead(reader.caller(), "WIRE_READ", "MCP_EXCHANGE", UUID.fromString(id), null, null,
                reader.reach().detail(Map.of("tool", String.valueOf(found.getFirst().line().toolName()))));
        return found.getFirst();
    }

    /** The columns of a line, in the order {@link #line} reads them. */
    private static final String LINE_COLUMNS = """
            id, occurred_at, channel, direction, tool_name, caller_subject, actor_type, agent_id,
            session_public_id, mcp_session_id, endpoint_name, outcome, status_code, error_text, duration_ms,
            request_bytes, response_bytes, truncated""";

    private static WireLine line(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new WireLine(rs.getString("id"), rs.getTimestamp("occurred_at").toInstant(),
                rs.getString("channel"), rs.getString("direction"), rs.getString("tool_name"),
                rs.getString("caller_subject"), rs.getString("actor_type"), rs.getString("agent_id"),
                rs.getString("session_public_id"), rs.getString("mcp_session_id"), rs.getString("endpoint_name"),
                rs.getString("outcome"), (Integer) rs.getObject("status_code"), rs.getString("error_text"),
                rs.getLong("duration_ms"), rs.getLong("request_bytes"), rs.getLong("response_bytes"),
                rs.getBoolean("truncated"));
    }

    /**
     * A channel as the reader names it, or null for every channel. An unknown
     * one is refused rather than ignored: a filter that silently matched
     * everything would show a validator traffic they asked not to see as if it
     * were the traffic they asked for.
     */
    private static String channel(String asked) {
        if (asked == null || asked.isBlank()) {
            return null;
        }
        var name = asked.trim().toUpperCase(java.util.Locale.ROOT);
        for (var heard : WireTap.Channel.values()) {
            if (heard.name().equals(name)) {
                return name;
            }
        }
        throw new IllegalArgumentException("The wire hears MCP, REST, SSE and HTTP; there is no channel '"
                + asked.trim() + "'.");
    }

    /**
     * What the capture holds, so a reader knows the shape before filtering —
     * of what they may read: a holder of named agents is told the totals of
     * their agents' rows, never the size of the rest.
     */
    private WireCounts counts(WireAccess.Reach reach) {
        var where = new StringBuilder("where 1 = 1");
        var args = new java.util.ArrayList<Object>();
        within(reach, where, args);
        var row = jdbc.queryForMap("""
                select count(*) as all_rows,
                       count(*) filter (where outcome = 'ANSWERED') as answered,
                       count(*) filter (where outcome = 'REFUSED')  as refused,
                       count(*) filter (where outcome = 'FAILED')   as failed,
                       count(*) filter (where direction = 'OUTBOUND') as outbound,
                       count(*) filter (where truncated) as truncated,
                       min(occurred_at) as oldest, max(occurred_at) as newest
                from mcp_exchange
                """ + where, args.toArray());
        var channels = new java.util.TreeMap<String, Long>();
        jdbc.query("select channel, count(*) as n from mcp_exchange " + where + " group by channel",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        channels.put(rs.getString("channel"), rs.getLong("n")), args.toArray());
        return new WireCounts(((Number) row.get("all_rows")).longValue(),
                ((Number) row.get("answered")).longValue(),
                ((Number) row.get("refused")).longValue(),
                ((Number) row.get("failed")).longValue(),
                ((Number) row.get("outbound")).longValue(),
                ((Number) row.get("truncated")).longValue(),
                channels,
                row.get("oldest") == null ? null : ((java.sql.Timestamp) row.get("oldest")).toInstant(),
                row.get("newest") == null ? null : ((java.sql.Timestamp) row.get("newest")).toInstant());
    }

    /** Who reads, and how much of the wire they may read. */
    record Reader(CallerIdentity caller, WireAccess.Reach reach) {
    }

    /**
     * A validator, a person given the wire of named agents, or nobody
     * (ADR-092). The same rule for every reader of the wire,
     * {@link WireDialogueController} too.
     *
     * <p>Decided here and not at the chain, deliberately: the chain lets only
     * a person through, and whether that person reads the wire, and how much
     * of it, is the record's to say on every request. A capture of every
     * exchange is the most revealing surface EdrakQi has.
     */
    static Reader reader(CallerIdentityResolver callerResolver, WireAccess access) {
        var caller = callerResolver.current();
        return new Reader(caller, access.reach(caller));
    }

    /**
     * Narrows a query to the rows within reach: the calling agent or the
     * endpoint consulted names a held agent, the agent filter's own rule.
     */
    static void within(WireAccess.Reach reach, StringBuilder where, java.util.List<Object> args) {
        if (reach.everything()) {
            return;
        }
        where.append(" and (lower(agent_id) = any(?) or lower(endpoint_name) = any(?))");
        args.add(reach.array());
        args.add(reach.array());
    }

    /**
     * Prefixed, and not for tidiness. These records are published as OpenAPI
     * schemas named after the type, and a plain {@code Line} here silently
     * overwrote {@link com.isc.edrak.session.SessionTrafficController}'s
     * {@code Line} in the document — so the contract for the conversation
     * surface began describing the shape of a wire row. Two unrelated records
     * sharing a simple name is a collision the generator resolves by losing
     * one of them, and the document test is what caught it.
     */
    /**
     * @param channel    where it was heard: MCP, REST, SSE or HTTP (V095)
     * @param statusCode the HTTP status a REST or HTTP exchange ended with, else null
     */
    public record WireLine(String id, Instant at, String channel, String direction, String toolName,
                       String callerSubject, String actorType, String agentId, String sessionId,
                       String mcpSessionId, String endpointName, String outcome, Integer statusCode,
                       String errorText, long durationMs, long requestBytes, long responseBytes,
                       boolean truncated) {
    }

    public record WireExchange(WireLine line, String request, String response) {
    }

    /**
     * @param truncated rows kept in part, so a reader knows how much of the
     *                  record is whole
     * @param channels  rows per channel
     */
    public record WireCounts(long all, long answered, long refused, long failed, long outbound,
                         long truncated, Map<String, Long> channels, Instant oldest, Instant newest) {
    }

    /**
     * @param capturing false when the tap is switched off, so an empty list is not read as silence
     * @param keepChars how much of each side a row keeps; past it the row says it is part
     * @param gaps      what this instance could not keep since it started — dropped
     *                  because the queue was full, or lost because the database
     *                  refused it — so "nothing happened" is never confused with
     *                  "we could not keep up"
     */
    public record WireCapture(boolean capturing, List<WireLine> lines, WireCounts counts, int watchers,
                              int keepChars, WireRecorder.Gaps gaps) {
    }

    /**
     * One session's conversation on every channel, oldest first.
     *
     * @param channels exchanges on this page per channel
     * @param next     where the next page starts, or null when this is the last
     */
    public record WireConversation(String sessionId, List<WireExchange> exchanges, Map<String, Long> channels,
                                   WirePage next, int keepChars) {
    }

    /** A cursor: the next page starts after this instant and, at it, after this exchange. */
    public record WirePage(Instant after, String afterId) {
    }
}
