package com.isc.edrak.console;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.MessageParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.type.TypeFactory;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Where a console conversation lives between requests, processes and tabs.
 *
 * <p>The model's history is written in the API's own JSON — the Anthropic
 * SDK's mapper reads it back into the same blocks — so a resumed chat
 * continues exactly where it stopped, tool results included. The transcript
 * and the produced objects are ours and use the application's mapper.
 * What is <em>not</em> stored: the agent's credential and its MCP connection.
 * Those are minted again for the person who resumes, because a key that
 * outlives the process is a key nobody is watching. Who may read another
 * person's conversation, and the record each reading leaves: ADR-049
 * amendment 1 (and C-11).
 */
@Component
public class ConsoleChatStore {

    /** One chat as stored. */
    public record Row(String id, String openedBy, String function, String purpose, Instant openedAt, boolean closed,
                      String relationshipSessionId, String agentSubject, String agentKeyPublicId, String agentId,
                      int statements, int agentTurns, long inputTokens, long outputTokens, long cacheReadTokens,
                      List<MessageParam> history, List<ConsoleChatSession.Turn> transcript,
                      List<ConsoleChatSession.Produced> produced, String counterpart, String counterpartAgentId,
                      List<MessageParam> archive, String model, String modelProvider, String modelVersion,
                      String modelDeployment, String modelProvenance, int calls, long cacheCreationTokens, int folds,
                      long lastContextTokens, boolean tokensEstimated) {
    }

    /** Consumption per model across every conversation on this instance. */
    /** @param estimated some of these counts are EdrakQi's estimate, the model having counted nothing back */
    public record ModelUsage(String model, long conversations, long calls, long inputTokens, long outputTokens,
                             long cacheReadTokens, long cacheCreationTokens, long folds, boolean estimated) {
    }

    public List<ModelUsage> usageByModel() {
        return jdbc.query("""
                SELECT coalesce(model, '(unknown)') AS model, count(*) AS conversations, sum(calls) AS calls,
                       sum(input_tokens) AS input_tokens, sum(output_tokens) AS output_tokens,
                       sum(cache_read_tokens) AS cache_read_tokens, sum(cache_creation_tokens) AS cache_creation_tokens,
                       sum(folds) AS folds, bool_or(tokens_estimated) AS estimated
                FROM console_chat GROUP BY 1 ORDER BY 3 DESC
                """, (rs, i) -> new ModelUsage(rs.getString("model"), rs.getLong("conversations"), rs.getLong("calls"),
                rs.getLong("input_tokens"), rs.getLong("output_tokens"), rs.getLong("cache_read_tokens"),
                rs.getLong("cache_creation_tokens"), rs.getLong("folds"), rs.getBoolean("estimated")));
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final com.fasterxml.jackson.databind.ObjectMapper sdkJson = ObjectMappers.jsonMapper();

    public ConsoleChatStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void save(ConsoleChatSession s, Instant now) {
        String history, transcript, produced, archive;
        try {
            history = sdkJson.writeValueAsString(s.history());
            archive = sdkJson.writeValueAsString(s.archive());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Console chat " + s.getId() + ": history not serialisable", e);
        }
        transcript = json.writeValueAsString(s.transcript());
        produced = json.writeValueAsString(s.produced());
        // The projections the review reads without opening the history: the last reveal, and what was recorded.
        var lastReveal = lastRevealIn(s.archive(), s.history());
        String lastRevealJson = null;
        if (lastReveal != null) {
            try { lastRevealJson = sdkJson.writeValueAsString(lastReveal); } catch (com.fasterxml.jackson.core.JsonProcessingException e) { lastRevealJson = null; }
        }
        var producedKinds = s.produced().stream().map(ConsoleChatSession.Produced::kind).distinct().toArray(String[]::new);
        var producedIds = s.produced().stream().map(ConsoleChatSession.Produced::publicId).filter(java.util.Objects::nonNull).distinct().toArray(String[]::new);
        jdbc.update("""
                INSERT INTO console_chat (id, opened_by, function, purpose, opened_at, closed, relationship_session_id,
                    agent_subject, agent_key_public_id, agent_id, statements, agent_turns, input_tokens, output_tokens,
                    cache_read_tokens, history, transcript, produced, updated_at, counterpart, counterpart_agent_id, history_archive,
                    model, calls, cache_creation_tokens, folds, last_context_tokens, last_reveal, produced_kinds, produced_ids,
                    model_provider, model_version, model_deployment, model_provenance, tokens_estimated)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET closed = EXCLUDED.closed, purpose = EXCLUDED.purpose,
                    relationship_session_id = EXCLUDED.relationship_session_id,
                    agent_subject = EXCLUDED.agent_subject, agent_key_public_id = EXCLUDED.agent_key_public_id,
                    agent_id = EXCLUDED.agent_id,
                    statements = EXCLUDED.statements, agent_turns = EXCLUDED.agent_turns,
                    input_tokens = EXCLUDED.input_tokens, output_tokens = EXCLUDED.output_tokens,
                    cache_read_tokens = EXCLUDED.cache_read_tokens, history = EXCLUDED.history,
                    transcript = EXCLUDED.transcript, produced = EXCLUDED.produced, updated_at = EXCLUDED.updated_at,
                    history_archive = EXCLUDED.history_archive, model = EXCLUDED.model, calls = EXCLUDED.calls,
                    cache_creation_tokens = EXCLUDED.cache_creation_tokens, folds = EXCLUDED.folds,
                    last_context_tokens = EXCLUDED.last_context_tokens, last_reveal = EXCLUDED.last_reveal,
                    produced_kinds = EXCLUDED.produced_kinds, produced_ids = EXCLUDED.produced_ids,
                    model_provider = EXCLUDED.model_provider, model_version = EXCLUDED.model_version,
                    model_deployment = EXCLUDED.model_deployment, model_provenance = EXCLUDED.model_provenance,
                    tokens_estimated = EXCLUDED.tokens_estimated
                """,
                s.getId(), s.getOpenedBy(), s.getFunction(), s.getPurpose(), Timestamp.from(s.getOpenedAt()), s.isClosed(),
                s.getRelationshipSessionId(), s.getAgentSubject(), s.getAgentKeyPublicId(), s.getAgentId(), s.getStatements(),
                s.agentTurns(), s.getInputTokens(), s.getOutputTokens(), s.getCacheReadTokens(),
                history, transcript, produced, Timestamp.from(now), s.getCounterpart(), s.getCounterpartAgentId(), archive,
                s.getModel(), s.getCalls(), s.getCacheCreationTokens(), s.getFolds(), s.getLastContextTokens(),
                lastRevealJson, producedKinds, producedIds,
                // Which model wrote it, and how much ISC knows about that
                // (Architecture, 25 September, R4). A provenance that lived
                // only in memory would make a record unresolvable after a
                // restart, which is the whole thing the ruling forbids.
                s.getProvenance() == null ? null : s.getProvenance().provider(),
                s.getProvenance() == null ? null : s.getProvenance().version(),
                s.getProvenance() == null ? null : s.getProvenance().deployment(),
                s.getProvenance() == null ? null : s.getProvenance().source().name(),
                s.isTokensEstimated());
    }

    /** The input of the last console_reveal_experience call across the archive and the history, or null. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> lastRevealIn(List<MessageParam> archive, List<MessageParam> history) {
        Map<String, Object> last = null;
        for (var part : List.of(archive, history)) {
            for (var message : part) {
                for (var block : message.content().blockParams().orElse(List.of())) {
                    var use = block.toolUse().orElse(null);
                    if (use != null && "console_reveal_experience".equals(use.name())) {
                        try {
                            var map = new java.util.LinkedHashMap<String, Object>();
                            use.input()._additionalProperties().forEach((k, v) -> map.put(k, v.convert(Object.class)));
                            last = map;
                        } catch (RuntimeException unreadable) {
                            // an unreadable reveal is not a reason to fail the write
                        }
                    }
                }
            }
        }
        return last;
    }

    /**
     * Every sentence EdrakQi has put on a button in this conversation.
     *
     * <p>Pressing a choice sends the button's own sentence as the person's
     * message — {@code chat.js} sets the input to {@code say || label} and
     * submits it — so what arrives is indistinguishable from typing. It is not
     * the same thing: the act is the person's and the words are EdrakQi's. Read
     * from the model history rather than remembered, because the history is
     * already persisted and already the record of what the conversation said,
     * and because a sentence is EdrakQi's however much later it comes back.
     *
     * <p>Both {@code say} and {@code label} are collected: the client prefers
     * {@code say} and falls back to {@code label}, so either can be what was
     * sent.
     */
    static java.util.Set<String> offeredSentences(List<MessageParam> archive, List<MessageParam> history) {
        var offered = new java.util.LinkedHashSet<String>();
        for (var part : List.of(archive, history)) {
            for (var message : part) {
                for (var block : message.content().blockParams().orElse(List.of())) {
                    var use = block.toolUse().orElse(null);
                    if (use == null || !"console_offer_choices".equals(use.name())) {
                        continue;
                    }
                    // Taken the way every other reader of a tool input takes it:
                    // _input() is the JSON the model sent, whether it arrived
                    // from the API or came back out of the store. `input()`
                    // throws here, which is worth knowing because it fails
                    // silently inside a catch and simply yields no sentences.
                    var fields = use._input().asObject()
                            .or(() -> use._input().asKnown().map(known -> known._additionalProperties()))
                            .orElse(Map.of());
                    var raw = fields.get("choices");
                    if (raw == null) {
                        continue;
                    }
                    try {
                        if (!(raw.convert(Object.class) instanceof List<?> choices)) {
                            continue;
                        }
                        for (var choice : choices) {
                            if (!(choice instanceof Map<?, ?> fieldsOfChoice)) {
                                continue;
                            }
                            for (var key : List.of("say", "label")) {
                                var value = fieldsOfChoice.get(key);
                                if (value != null && !String.valueOf(value).isBlank()) {
                                    offered.add(String.valueOf(value).strip());
                                }
                            }
                        }
                    } catch (RuntimeException unreadable) {
                        // An unreadable choice list is not a reason to fail a turn.
                        // It costs the mark on that one sentence, nothing else.
                    }
                }
            }
        }
        return offered;
    }

    /** A conversation's projection for the review: its last reveal and whether it recorded an experience. */
    public record RevealRow(String id, String openedBy, String purpose, String counterpart, String openedAt, Map<String, Object> reveal) {
    }

    /** Conversations that revealed an experience nobody recorded: everyone's, or one person's. */
    @SuppressWarnings("unchecked")
    public List<RevealRow> unrecordedReveals(String openedBy) {
        var sql = "SELECT id, opened_by, purpose, counterpart, opened_at::text AS opened_at, last_reveal::text AS reveal FROM console_chat "
                + "WHERE last_reveal IS NOT NULL AND NOT ('EXPERIENCE' = ANY(produced_kinds))" + (openedBy == null ? "" : " AND opened_by = ?")
                + " ORDER BY opened_at DESC";
        var rows = openedBy == null ? jdbc.queryForList(sql) : jdbc.queryForList(sql, openedBy);
        var out = new java.util.ArrayList<RevealRow>();
        for (var r : rows) {
            try {
                out.add(new RevealRow(String.valueOf(r.get("id")), String.valueOf(r.get("opened_by")), r.get("purpose") == null ? null : String.valueOf(r.get("purpose")),
                        String.valueOf(r.get("counterpart")), String.valueOf(r.get("opened_at")), json.readValue(String.valueOf(r.get("reveal")), Map.class)));
            } catch (RuntimeException unreadable) {
                // skip a row whose projection cannot be read
            }
        }
        return out;
    }

    /** The last reveal of the conversations that produced this object, newest conversation last. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> latestRevealFor(String producedPublicId) {
        Map<String, Object> last = null;
        for (var r : jdbc.queryForList("SELECT last_reveal::text AS reveal FROM console_chat WHERE produced_ids @> ARRAY[?]::text[] AND last_reveal IS NOT NULL ORDER BY opened_at", producedPublicId)) {
            try { last = json.readValue(String.valueOf(r.get("reveal")), Map.class); } catch (RuntimeException unreadable) { /* keep the earlier one */ }
        }
        return last;
    }

    /** The conversations that produced this object, oldest first, as the review lists them. */
    public List<Map<String, Object>> producing(String producedPublicId) {
        return jdbc.queryForList(
                "SELECT id, purpose, opened_by, counterpart, opened_at::text AS opened_at FROM console_chat WHERE produced_ids @> ARRAY[?]::text[] ORDER BY opened_at",
                producedPublicId);
    }

    /** Older rows, written before V038, get their projections once at startup. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void backfillProjections() {
        var ids = jdbc.queryForList("SELECT id FROM console_chat WHERE last_reveal IS NULL AND produced_kinds = '{}' "
                + "AND (history::text LIKE '%console_reveal_experience%' OR history_archive::text LIKE '%console_reveal_experience%' OR produced::text <> '[]')", String.class);
        var done = 0;
        for (var id : ids) {
            try {
                var row = find(id).orElse(null);
                if (row == null) continue;
                var reveal = lastRevealIn(row.archive() == null ? List.of() : row.archive(), row.history());
                var kinds = row.produced().stream().map(ConsoleChatSession.Produced::kind).distinct().toArray(String[]::new);
                var pids = row.produced().stream().map(ConsoleChatSession.Produced::publicId).filter(java.util.Objects::nonNull).distinct().toArray(String[]::new);
                jdbc.update("UPDATE console_chat SET last_reveal = ?::jsonb, produced_kinds = ?, produced_ids = ? WHERE id = ?",
                        reveal == null ? null : sdkJson.writeValueAsString(reveal), kinds, pids, id);
                done++;
            } catch (Exception failure) {
                // a row that cannot be projected keeps its history; the review simply does not list its reveal
            }
        }
        if (done > 0) {
            org.slf4j.LoggerFactory.getLogger(ConsoleChatStore.class).info("Console chats: projected the reveals of {} older conversation(s)", done);
        }
    }

    /**
     * What this person last said in their own console conversations, for the language they speak: the last
     * statement of their most recent chat with a person's words in it; empty when they never spoke.
     */
    public Optional<String> lastStatementBy(String openedBy) {
        if (openedBy == null) {
            return Optional.empty();
        }
        return jdbc.queryForList("""
                select (select e ->> 'text' from jsonb_array_elements(c.transcript) with ordinality t(e, i)
                         where e ->> 'speaker' = 'HUMAN' order by i desc limit 1)
                from console_chat c
                where c.opened_by = ? and c.counterpart = 'HUMAN' and c.transcript @> '[{"speaker":"HUMAN"}]'
                order by c.updated_at desc limit 1""", String.class, openedBy).stream()
                .filter(t -> t != null && !t.isBlank()).findFirst();
    }

    public Optional<Row> find(String id) {
        var rows = jdbc.query("SELECT * FROM console_chat WHERE id = ?", this::row, id);
        return rows.stream().findFirst();
    }

    /** The chat that holds this relationship session, if one does (V109 indexes it). */
    public Optional<Row> findByRelationship(String relationshipSessionId) {
        var rows = jdbc.query("SELECT * FROM console_chat WHERE relationship_session_id = ? ORDER BY opened_at DESC "
                + "LIMIT 1", this::row, relationshipSessionId);
        return rows.stream().findFirst();
    }

    /** A person's chats, newest first, without their bodies parsed twice: the row is small enough. */
    public List<Row> mine(String subject) {
        return jdbc.query("SELECT * FROM console_chat WHERE opened_by = ? ORDER BY opened_at DESC", this::row, subject);
    }

    /** The ids of a person's chats, newest first - the list restores only what is not already in memory. */
    public List<String> mineIds(String subject) {
        return jdbc.queryForList("SELECT id FROM console_chat WHERE opened_by = ? ORDER BY opened_at DESC", String.class, subject);
    }

    /**
     * The conversations an agent held with EdrakQi, newest first.
     *
     * <p>Sixty-seven of them existed before anything could show one: they are
     * opened by the agent's own credential, so they were nobody's "mine" and
     * the console had no page for them. The owner could watch EdrakQi talk to
     * a person and not watch it talk to the enterprise.
     */
    public List<String> agentConversationIds(int limit) {
        return jdbc.queryForList("SELECT id FROM console_chat WHERE counterpart = 'AGENT' "
                + "ORDER BY updated_at DESC LIMIT ?", String.class, Math.max(1, Math.min(limit, 200)));
    }

    /**
     * One person's conversation, as listed to a validator entitled to read it
     * (ADR-049 amendment 1). No words: the list says whose it is, what it was
     * for and what it produced; the words are read one conversation at a
     * time, and each such read is audited.
     *
     * @param closedAt when the row was last written if it is closed — the
     *                 close writes it, and nothing records the close apart;
     *                 a rename after closing moves it
     */
    public record PersonConversation(String id, String owner, String ownerFunction, String purpose, Instant openedAt,
                                     Instant closedAt, boolean closed, int statements, String model,
                                     List<String> producedIds) {
    }

    /** Every person's conversation (not an agent's), most recently active first. */
    public List<PersonConversation> peopleConversations(int limit) {
        return jdbc.query("SELECT id, opened_by, function, purpose, opened_at, closed, updated_at, statements, model, "
                        + "produced_ids FROM console_chat WHERE counterpart <> 'AGENT' ORDER BY updated_at DESC LIMIT ?",
                (rs, i) -> {
                    var closed = rs.getBoolean("closed");
                    var ids = rs.getArray("produced_ids");
                    return new PersonConversation(rs.getString("id"), rs.getString("opened_by"), rs.getString("function"),
                            rs.getString("purpose"), rs.getTimestamp("opened_at").toInstant(),
                            closed ? rs.getTimestamp("updated_at").toInstant() : null, closed, rs.getInt("statements"),
                            rs.getString("model"),
                            ids == null ? List.of() : List.of((String[]) ids.getArray()));
                }, Math.max(1, Math.min(limit, 500)));
    }

    /** Somebody who read a person's conversation, as the person is shown it. */
    public record Reading(String reader, String readerFunction, Instant at) {
    }

    /** The audit action that counts as a reading of a person's conversation by someone else. */
    static final String PERSON_CONVERSATION_READ = "PERSON_CONVERSATION_READ";

    /**
     * Who has read each of these conversations, newest first, at most
     * {@code perChat} each — drawn from the audit, which is append-only, so
     * what a person is shown cannot be tidied away by the reader.
     */
    public Map<String, List<Reading>> readingsOf(java.util.Collection<String> chatIds, int perChat) {
        if (chatIds.isEmpty()) {
            return Map.of();
        }
        var out = new java.util.LinkedHashMap<String, List<Reading>>();
        jdbc.query("SELECT object_public_id, actor, reader_function, occurred_at FROM ("
                        + "SELECT object_public_id, actor, detail ->> 'readerFunction' AS reader_function, occurred_at, "
                        + "row_number() OVER (PARTITION BY object_public_id ORDER BY occurred_at DESC) AS n "
                        + "FROM audit_event WHERE object_type = 'CONSOLE_CHAT' AND action = ? AND outcome = 'ALLOWED' "
                        + "AND object_public_id = ANY (?)) r WHERE n <= ? ORDER BY object_public_id, occurred_at DESC",
                rs -> {
                    out.computeIfAbsent(rs.getString("object_public_id"), k -> new java.util.ArrayList<>())
                            .add(new Reading(rs.getString("actor"), rs.getString("reader_function"),
                                    rs.getTimestamp("occurred_at").toInstant()));
                },
                PERSON_CONVERSATION_READ, chatIds.toArray(String[]::new), Math.max(1, perChat));
        return out;
    }

    public void delete(String id) {
        jdbc.update("DELETE FROM console_chat WHERE id = ?", id);
    }

    public int openCount() {
        var n = jdbc.queryForObject("SELECT count(*) FROM console_chat WHERE NOT closed", Integer.class);
        return n == null ? 0 : n;
    }

    private Row row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        List<MessageParam> history;
        List<MessageParam> archive;
        try {
            history = sdkJson.readValue(rs.getString("history"),
                    sdkJson.getTypeFactory().constructCollectionType(List.class, MessageParam.class));
            var archived = rs.getString("history_archive");
            archive = archived == null ? List.of() : sdkJson.readValue(archived,
                    sdkJson.getTypeFactory().constructCollectionType(List.class, MessageParam.class));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Console chat " + rs.getString("id") + ": stored history unreadable", e);
        }
        TypeFactory types = json.getTypeFactory();
        List<ConsoleChatSession.Turn> transcript = json.readValue(rs.getString("transcript"),
                types.constructCollectionType(List.class, ConsoleChatSession.Turn.class));
        List<ConsoleChatSession.Produced> produced = json.readValue(rs.getString("produced"),
                types.constructCollectionType(List.class, ConsoleChatSession.Produced.class));
        return new Row(rs.getString("id"), rs.getString("opened_by"), rs.getString("function"), rs.getString("purpose"),
                rs.getTimestamp("opened_at").toInstant(), rs.getBoolean("closed"), rs.getString("relationship_session_id"),
                rs.getString("agent_subject"), rs.getString("agent_key_public_id"), rs.getString("agent_id"),
                rs.getInt("statements"),
                rs.getInt("agent_turns"), rs.getLong("input_tokens"), rs.getLong("output_tokens"),
                rs.getLong("cache_read_tokens"), history, transcript, produced,
                rs.getString("counterpart"), rs.getString("counterpart_agent_id"), archive,
                rs.getString("model"), rs.getString("model_provider"), rs.getString("model_version"),
                rs.getString("model_deployment"), rs.getString("model_provenance"),
                rs.getInt("calls"), rs.getLong("cache_creation_tokens"), rs.getInt("folds"),
                rs.getLong("last_context_tokens"), rs.getBoolean("tokens_estimated"));
    }
}
