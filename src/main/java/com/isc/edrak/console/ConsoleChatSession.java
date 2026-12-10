package com.isc.edrak.console;

import com.anthropic.models.messages.MessageParam;
import com.isc.edrak.access.ChatAgentCredentials;
import com.anthropic.models.messages.Tool;
import io.modelcontextprotocol.client.McpSyncClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One open conversation between a person at the console and the agent.
 *
 * <p>Two records are kept side by side, because they answer different
 * questions. The <em>history</em> is what the model sees — every block, tool
 * call and tool result, in the API's own shape, so the next request continues
 * exactly where the last one stopped. The <em>transcript</em> is what a
 * person could later seal as a conversation source (ADR-036): the human's
 * statements numbered in order, each with the function that spoke it and
 * when; and the agent's turns beside them, marked as the agent's, which is
 * what they are — never statements.
 *
 * <p>The session is held in memory while the process runs and written
 * through to {@link ConsoleChatStore} after every turn, so it outlives the
 * process and the tab. What does not outlive the process is the agent's
 * credential and connection: a resumed chat mints them again for the person
 * who resumes it. A chat at the console is a working session, not a record;
 * the record is whatever it proposed into the store, and — once sealed — the
 * transcript.
 */
public class ConsoleChatSession {

    /** A human statement, in ADR-036's shape, or an agent turn beside it. */
    public record Turn(int sequence, String speaker, String speakerFunction, String text, Instant at) {
        public boolean isStatement() {
            return "HUMAN".equals(speaker);
        }
    }

    private final String id;
    private final String openedBy;
    private final String function;
    private final String agentKeyPublicId;
    private volatile ChatAgentCredentials.Credential credential;
    private final String agentSubject;
    /** The agent this chat acts as, as its credential named it when the relationship opened. */
    private volatile String agentId;
    private volatile String purpose;
    private final Instant openedAt;
    /** HUMAN (a person at the console) or AGENT (an agent such as Labeeb, in the same conversation). */
    private volatile String counterpart = "HUMAN";
    /** The console's language for this conversation ("ar" = Iraqi Arabic, "en"); set by the surface on every turn. */
    private volatile String language;

    void language(String language) {
        if (language != null && !language.isBlank()) {
            this.language = language;
        }
    }

    public String getLanguage() {
        return language;
    }
    private volatile String counterpartAgentId;
    private volatile McpSyncClient mcp;
    private volatile List<Tool> tools;
    // Appended on the turn's thread, read on request threads (the list, the replay, a rename
    // mid-turn): copy-on-write, so a reader always iterates a consistent snapshot.
    private final List<MessageParam> history = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** What the model no longer sees verbatim (folded into a state), kept whole for the replay. */
    private final List<MessageParam> archive = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<Turn> transcript = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<Produced> produced = new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * A governed object this conversation wrote, so the person can be shown
     * what happens next without reading ids out of tool results.
     *
     * @param kind      KNOWLEDGE, EXPERIENCE, DECISION, LEARNING, EPISODE or PERSONA (and the console's own kinds)
     * @param domains   the domains it was filed under — they decide who confirms
     */
    public record Produced(String kind, String publicId, Long version, String state,
                           String title, List<String> domains, Instant at) {
    }
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private volatile boolean closed;
    /** The ARP-001 relationship this chat runs as (WP1); null when the relationship could not be opened. */
    private volatile String relationshipSessionId;
    private volatile int agentTurns;
    private volatile long inputTokens;
    private volatile long outputTokens;
    private volatile long cacheReadTokens;
    private volatile int statements;

    ConsoleChatSession(String id, String openedBy, String function, String agentKeyPublicId,
                       String agentSubject, String purpose, Instant openedAt, McpSyncClient mcp,
                       List<Tool> tools) {
        this.id = id;
        this.openedBy = openedBy;
        this.function = function;
        this.agentKeyPublicId = agentKeyPublicId;
        this.agentSubject = agentSubject;
        this.purpose = purpose;
        this.openedAt = openedAt;
        this.mcp = mcp;
        this.tools = List.copyOf(tools);
    }

    /** A chat read back from the store: everything but a credential and a connection. */
    static ConsoleChatSession restore(ConsoleChatStore.Row row) {
        var s = new ConsoleChatSession(row.id(), row.openedBy(), row.function(), row.agentKeyPublicId(),
                row.agentSubject(), row.purpose(), row.openedAt(), null, List.of());
        s.agentId = row.agentId();
        // Written before typed words were neutralised, a stored history may still
        // carry a person's words that read as control; they are rewritten on the way in.
        s.history.addAll(ConsoleChatService.restoredHistory(row.history()));
        s.archive.addAll(row.archive() == null ? List.of() : row.archive());
        s.transcript.addAll(row.transcript());
        s.produced.addAll(row.produced());
        s.statements = row.statements();
        s.agentTurns = row.agentTurns();
        s.inputTokens = row.inputTokens();
        s.outputTokens = row.outputTokens();
        s.cacheReadTokens = row.cacheReadTokens();
        s.relationshipSessionId = row.relationshipSessionId();
        s.closed = row.closed();
        s.counterpart = row.counterpart() == null ? "HUMAN" : row.counterpart();
        s.model = row.model();
        if (row.modelProvenance() != null) {
            s.provenance = new ModelProvenance(row.modelProvider(), row.model(), row.modelVersion(),
                    row.modelDeployment(), ModelProvenance.Source.valueOf(row.modelProvenance()));
        }
        s.calls = row.calls();
        s.cacheCreationTokens = row.cacheCreationTokens();
        s.folds = row.folds();
        s.lastContextTokens = row.lastContextTokens();
        s.tokensEstimated = row.tokensEstimated();
        s.counterpartAgentId = row.counterpartAgentId();
        // A chat resumed after a restart still holds the reveal it made: the
        // history is where it lives, and the relation it carries must survive
        // the process the same way the conversation does.
        s.lastReveal = ConsoleChatStore.lastRevealIn(s.archive, s.history);
        return s;
    }

    /** Whether the agent can act: a restored chat has no connection until someone resumes it. */
    boolean isConnected() {
        return mcp != null;
    }

    void connect(McpSyncClient mcp, List<Tool> tools, ChatAgentCredentials.Credential credential) {
        this.mcp = mcp;
        this.tools = List.copyOf(tools);
        this.credential = credential;
    }

    void counterpart(String kind, String agentId) {
        this.counterpart = kind;
        this.counterpartAgentId = agentId;
    }

    public String getCounterpart() {
        return counterpart;
    }

    public String getCounterpartAgentId() {
        return counterpartAgentId;
    }

    public boolean isAgentCounterpart() {
        return "AGENT".equals(counterpart);
    }

    /**
     * A person's words relayed verbatim by an agent counterpart: a statement,
     * numbered, spoken by that person's function. On the relationship record it
     * is relayed testimony, labelled with the agent that relayed it: the agent
     * is the one talking to us, so it is the agent's account of the person's
     * words, never the person's own first-hand.
     */
    Turn relayedStatement(String text, String speakerFunction, Instant at) {
        var turn = new Turn(++statements, "HUMAN", speakerFunction, text, at);
        transcript.add(turn);
        return turn;
    }

    /** The agent counterpart's own words: a turn beside the record, marked as the counterpart's, never evidence. */
    Turn counterpartTurn(String text, Instant at) {
        var turn = new Turn(0, "COUNTERPART", counterpartAgentId, text, at);
        transcript.add(turn);
        return turn;
    }

    /** Claims the session for one message; false if another is in flight. */
    boolean claim() {
        return busy.compareAndSet(false, true);
    }

    void release() {
        busy.set(false);
    }

    Turn statement(String text, Instant at) {
        var turn = new Turn(++statements, "HUMAN", function, text, at);
        transcript.add(turn);
        return turn;
    }

    Turn agentTurn(String text, Instant at) {
        var turn = new Turn(0, "AGENT", null, text, at);
        transcript.add(turn);
        agentTurns++;
        return turn;
    }

    int agentTurns() {
        return agentTurns;
    }

    private int reveals;
    /**
     * The last reveal's own input, kept so that what EdrakQi perceived about
     * how this experience connects survives to the moment of recording. The
     * reveal itself records nothing; the relation it carries is proposed when
     * the experience is written, and without this it was read by the person
     * and then dropped.
     */
    private volatile java.util.Map<String, Object> lastReveal;

    /** One more proposal shown to the person; numbered within the conversation. */
    int reveal() {
        return ++reveals;
    }

    void revealed(java.util.Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return;
        }
        // Copied field by field rather than with Map.copyOf: a model may send
        // a key with a null value, and a reveal must never be what breaks a
        // turn.
        var kept = new java.util.LinkedHashMap<String, Object>();
        input.forEach((key, value) -> {
            if (key != null && value != null) {
                kept.put(key, value);
            }
        });
        this.lastReveal = java.util.Collections.unmodifiableMap(kept);
    }

    /** What EdrakQi last revealed in this conversation, or null; the latest reveal stands. */
    public java.util.Map<String, Object> lastReveal() {
        return lastReveal;
    }

    void bindRelationship(String sessionPublicId) {
        this.relationshipSessionId = sessionPublicId;
    }

    public String getRelationshipSessionId() {
        return relationshipSessionId;
    }

    void account(long input, long output, long cacheRead) {
        account(input, output, cacheRead, 0);
    }

    void account(long input, long output, long cacheRead, long cacheCreation) {
        account(input, output, cacheRead, cacheCreation, false);
    }

    /**
     * One model call's usage, in the model's own units; the context it was handed = input + cache read + cache write.
     *
     * @param estimated the provider counted nothing back and these are EdrakQi's estimate; once a
     *                  conversation holds an estimate its totals are estimates
     */
    void account(long input, long output, long cacheRead, long cacheCreation, boolean estimated) {
        tokensEstimated |= estimated;
        inputTokens += input;
        outputTokens += output;
        cacheReadTokens += cacheRead;
        cacheCreationTokens += cacheCreation;
        calls++;
        lastContextTokens = input + cacheRead + cacheCreation;
    }

    private String model;
    private ModelProvenance provenance;
    private int calls;
    private long cacheCreationTokens;
    private int folds;
    private int promptOverheadTokens;
    private long lastContextTokens;
    private boolean tokensEstimated;

    /** Whether any of the token counts are EdrakQi's estimate rather than the provider's own. */
    public boolean isTokensEstimated() {
        return tokensEstimated;
    }

    void model(String model) {
        this.model = model;
    }

    /**
     * Which model wrote the turn just answered, and how ISC knows it
     * (Architecture, 25 September, R4). Kept on the conversation so a record
     * can always be resolved to what produced it.
     */
    void provenance(ModelProvenance provenance) {
        if (provenance == null) {
            return;
        }
        this.provenance = provenance;
        if (provenance.modelId() != null && !provenance.modelId().isBlank()) {
            this.model = provenance.modelId();
        }
    }

    public ModelProvenance getProvenance() {
        return provenance;
    }

    /** What the prompt costs before any history: the instruction and the tools. */
    void promptOverhead(int tokens) {
        this.promptOverheadTokens = tokens;
    }

    public int getPromptOverheadTokens() {
        return promptOverheadTokens;
    }

    void folded() {
        folds++;
    }

    public String getModel() {
        return model;
    }

    public int getCalls() {
        return calls;
    }

    public long getCacheCreationTokens() {
        return cacheCreationTokens;
    }

    public int getFolds() {
        return folds;
    }

    public long getLastContextTokens() {
        return lastContextTokens;
    }

    void markClosed() {
        closed = true;
    }

    public String getId() {
        return id;
    }

    public String getOpenedBy() {
        return openedBy;
    }

    public String getFunction() {
        return function;
    }

    public String getAgentKeyPublicId() {
        return agentKeyPublicId;
    }

    void setCredential(ChatAgentCredentials.Credential credential) {
        this.credential = credential;
        if (credential != null && credential.agentId() != null && !credential.agentId().isBlank()) {
            this.agentId = credential.agentId();
        }
    }

    /** Who this chat acts as. Written down, because a credential is not always in hand. */
    public String getAgentId() {
        return agentId;
    }

    void agentId(String agentId) {
        this.agentId = agentId;
    }

    ChatAgentCredentials.Credential getCredential() {
        return credential;
    }

    public String getAgentSubject() {
        return agentSubject;
    }

    /** What the person said the chat is for; the conversation's title. */
    /** The person's name for the conversation; changes nothing on the record. */
    synchronized void rename(String purpose) {
        this.purpose = purpose == null || purpose.isBlank() ? null : purpose.strip();
    }

    /** Names the conversation after its topic, unless it already has a name; whether it did. */
    synchronized boolean nameIfUnnamed(String title) {
        if (purpose != null || title == null || title.isBlank()) {
            return false;
        }
        purpose = title.strip();
        return true;
    }

    public String getPurpose() {
        return purpose;
    }

    public Instant getOpenedAt() {
        return openedAt;
    }

    McpSyncClient mcp() {
        return mcp;
    }

    /** EdrakQi's own tools, then whatever the conversation may consult right now (set before each turn). */
    private volatile List<Tool> consult = List.of();

    void consult(List<Tool> extra) {
        this.consult = List.copyOf(extra);
    }

    List<Tool> tools() {
        if (consult.isEmpty()) {
            return tools;
        }
        var all = new ArrayList<Tool>(tools);
        all.addAll(consult);
        return all;
    }

    List<MessageParam> history() {
        return history;
    }

    List<MessageParam> archive() {
        return archive;
    }

    /** The audiences this conversation has named, by reference or code, the most recent last ({@link AudiencesNamed}). */
    public List<String> audiencesNamed() {
        return AudiencesNamed.in(archive, history);
    }

    void produced(Produced object) {
        produced.add(object);
    }

    public List<Produced> produced() {
        return List.copyOf(produced);
    }

    public List<Turn> transcript() {
        return List.copyOf(transcript);
    }

    /** The size of the history in tokens as last measured (after a turn, or once on first read). */
    private volatile int historyTokens = -1;

    void historyTokensEstimate(int tokens) {
        this.historyTokens = tokens;
    }

    int historyTokensEstimate(java.util.function.IntSupplier measure) {
        var t = historyTokens;
        if (t < 0) {
            t = measure.getAsInt();
            historyTokens = t;
        }
        return t;
    }

    public boolean isBusy() {
        return busy.get();
    }

    public boolean isClosed() {
        return closed;
    }

    public long getInputTokens() {
        return inputTokens;
    }

    public long getOutputTokens() {
        return outputTokens;
    }

    public long getCacheReadTokens() {
        return cacheReadTokens;
    }

    public int getStatements() {
        return statements;
    }
}
