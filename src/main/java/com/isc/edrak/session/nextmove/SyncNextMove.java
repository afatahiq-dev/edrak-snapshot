package com.isc.edrak.session.nextmove;

import com.isc.edrak.common.Classification;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.pain.PainHelixWeights;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.TurnPayloads;
import com.isc.edrak.session.continuity.Initiation;
import com.isc.edrak.session.continuity.OpenInitiations;
import com.isc.edrak.session.expertpain.ExpertPains;
import com.isc.edrak.session.intervention.UnrecordedWordsPrompt;
import com.isc.edrak.session.unrecorded.UnrecordedWords;
import com.isc.edrak.session.landscape.ServiceLandscape;
import com.isc.edrak.session.landscape.ServiceLandscapes;
import com.isc.edrak.session.nextmove.EdrakQiTurn.NextMove;
import com.isc.edrak.session.settled.ConversationDigests;
import com.isc.edrak.session.settled.Settled;
import com.isc.edrak.session.settled.TopicSpans;
import com.isc.edrak.session.topic.ConversationTopicShifted;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.topic.Topic;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The answer to a sync is EdrakQi's turn, not a receipt (owner, 19 October 2026).
 *
 * <p>SES-00000638 (a health consultation, 361 turns over 10 and 19 October): Labeeb drove alone. 249 syncs were each
 * answered {@code {"recorded":1,"ignored":0}}; the person's core pain — patients wait three to four hours amid
 * crowding to see a doctor — was never proposed; a confirmed experience two recalls returned was never shown to the
 * person; and when the person asked "when will you finish??" Labeeb told them a build permission awaited management
 * approval, though nothing had been submitted. EdrakQi held what the agent needed and said none of it in the one
 * answer the agent reads on every turn.
 *
 * <p>So every sync's answer now carries {@link EdrakQiTurn}: what EdrakQi says to the agent and up to three moves,
 * ranked, each still open —
 *
 * <ol>
 *   <li>{@code PROPOSE_UNRECORDED}: words the person said that EdrakQi already asked to be proposed
 *       ({@code UNRECORDED_WORDS}) and nothing proposed from the conversation holds;</li>
 *   <li>{@code RESOLVE_CONTRADICTION}: two answers of the person's to the same question that differ, as the
 *       conversation's digest ({@link ConversationDigests}) holds them, that the agent has not yet asked about —
 *       quote both and ask once which holds;</li>
 *   <li>{@code NEGOTIATION_RESPOND} (ADR-088): a negotiation offered to this agent in this conversation whose round
 *       waits on its answer — read it with {@code edrak.get_negotiation}, then agree or counter — or its
 *       DECISION_REQUEST, with nothing recorded since — record what the people decided;</li>
 *   <li>{@code RESUME_INITIATION} (ADR-091): the person speaking is linked to their account and left something open in
 *       another conversation — on the console, or with another agent — ({@link OpenInitiations}): tell them what is
 *       open and go on from its next step, naming it. Said once per item and standing (its state and next step), never
 *       resting as a kind; one that only awaits someone else ranks last. The turn carries the initiations themselves as
 *       {@code initiations}; neither is written to the session's log;</li>
 *   <li>{@code LANDSCAPE}: in a business agent's conversation (Nawaar's), one gap in the area's service landscape
 *       ({@link ServiceLandscape}, ADR-078) — a service no pattern links to another, a pattern that does not say who
 *       pays whom or how it settles, a pain tied to no service, too few services — named concretely, with Helix's
 *       example of such a handoff when it has one; never the same gap twice;</li>
 *   <li>{@code USE_EXPERIENCE}: a confirmed experience matching the conversation — its {@code PREVIOUS_EXPERIENCE}
 *       intervention, or the agent's own recall — that nothing from the conversation was proposed against and the
 *       agent has not named to the person;</li>
 *   <li>{@code PROPOSE_EXPERIENCE} (ADR-088): the conversation's pains stand — or Helix suggested experiences like
 *       this — and no experience is in play: ask for the experience, from the core pain, in the person's words;</li>
 *   <li>{@code PROPOSE_SOLUTION} (ADR-088): in a customer conversation, the person's pain stands with nothing from
 *       them removing it, the weightiest first: ask what would, and propose it against the pain;</li>
 *   <li>{@code RECOGNISE_SIMILAR_PAIN} (1 November 2026): Helix weighed a pain this conversation brought and named
 *       pains like it met elsewhere — ask the person whether one of them says theirs better, or adds to it; their own
 *       words stay the pain's record. And when Helix judged the pain core and named experiences built around the world
 *       to remove it, while no experience is placed for the pain, {@code PROPOSE_EXPERIENCE} offers those experiences,
 *       as Helix's view, for the person to adapt one or describe their own;</li>
 *   <li>{@code STRENGTHEN_PAIN} (9 November 2026, ADR-103 amendment 1): Helix weighed a pain this conversation brought,
 *       still proposed, and did not judge it both real and core — ask the person to say more or reword it, so it is
 *       weighed again; a weighing that judges it real and core confirms it;</li>
 *   <li>{@code CONFIRM_PERSONA} (9 November 2026, ADR-103 amendment 1a): a pain this conversation brought, still
 *       proposed, names an audience nobody confirmed, and Helix suggested its definition — tell the person how Helix
 *       describes them, as its view at 0.5; if they agree, confirm it with {@code edrak.confirm_persona}, and where they
 *       disagree, propose their definition with {@code edrak.propose_persona}. Confirming it releases the pain;</li>
 *   <li>{@code RESOLVED_ELSEWHERE} (6 November 2026): Helix judged a pain this conversation brought core and named
 *       experiences built around the world to remove it, and the pain is met in an experience already (a broken
 *       experience) or {@code PROPOSE_EXPERIENCE} is not offering them: ask the person — expert or customer — to
 *       confirm whether theirs is the pain identified and resolved there, and, if it is, what of that resolution they
 *       would want, proposed against the pain in their words;</li>
 *   <li>{@code INVESTIGATE} (ADR-100 part A): in a business agent's conversation (Nawaar's), an alternative, a
 *       challenge or an experiment Helix offered on a pain of this conversation, once EdrakQi checked it against its
 *       memory ({@code CHA-}) — the question to put to the expert, what would change the hypothesis, and what memory
 *       holds against it, by reference; caused by the SUG- and the CHA-. It keeps a slot, after the landscape's;</li>
 *   <li>{@code EXPLAIN_REASONING} (ADR-012 amendment 1, 1 November 2026): an experience this conversation proposed
 *       that no decision explains, proposed or confirmed — ask the person why it should work this way, concretely,
 *       and record their reasons with {@code edrak.record_decision} about it, in their words. It keeps a slot, after
 *       the class's own, while it stands;</li>
 *   <li>{@code EXPERT_PAIN_PROBE}: a pain domain experts brought through Nawaar, in an area close to this customer's
 *       problem and about it ({@link ExpertPains}, ADR-077) — to ask whether the customer meets it, in their own
 *       words, and if they confirm it, to file their words with {@code corroborates} naming it; a customer
 *       conversation only, one pain at a time, three at most, never the same pain twice;</li>
 *   <li>{@code FILL_FACET}: the facet the experience in focus still lacks, with the question to ask — the money,
 *       trust, dispute, cost and business-model facets as a transaction pattern (ADR-088); it rotates through the
 *       missing facets rather than giving up, and keeps a slot of its own;</li>
 *   <li>{@code HELIX_SUGGESTS}: what Helix, asked in the conversation's background (ADR-053 amendment 3), suggests
 *       for a missing facet or for experiences like this one — its view, for the agent to ask the person about in
 *       the person's own words; never put in their mouth, never ISC's knowledge;</li>
 *   <li>{@code VISION_EVIDENCE}: a vision statement asked here that nothing confirmed addresses yet;</li>
 *   <li>{@code ANSWER_INTERVENTION}: a BLOCKING intervention not yet acknowledged;</li>
 *   <li>{@code CLOSE_WELL}: the person asks what happens now — the truthful next step, no promises, no approval
 *       that does not exist; or, in a customer conversation, the person closes the scope («خل نوقف هنا هذا MVP»,
 *       "that's the MVP") or answers the agent's goodbye, and nothing from the current topic is proposed yet — then
 *       the MVP is to be summarised in their words and proposed before the conversation ends (SES-00000995: 88 turns
 *       on surplus routing, nothing filed). That one leads the moves, and is sent once a topic. And, in every
 *       relationship conversation, when the picture is complete ({@code closing: COMPLETE}): nothing is left to put
 *       to the person — every move was acted on, answered or set aside — and the conversation has substance (the
 *       person spoke, and something from it is on the record). Then the agent offers to close: it summarises what is
 *       on the record, thanks the person and closes with {@code edrak.relationship_close} unless they want to add
 *       something. SES-00001000 and SES-00001001 ran past 500 turns each and were never told the picture was
 *       complete: a business agent's only closing was the answer to "what happens next" ({@code ANSWER_NEXT}).</li>
 * </ol>
 *
 * <p>And, when the person's last words say they do not know, the standing guardrail: record it as undecided, never
 * propose a policy for them. A question the digest holds as settled is never directed again: the agent was answered.
 * One move of each kind, the first still open of it; at most three. When there is nothing
 * to say the turn is null.
 *
 * <p><strong>Three slots, two of them never taken.</strong> {@code ANSWER_INTERVENTION} and {@code CLOSE_WELL} are
 * never displaced. A customer conversation's {@code EXPERT_PAIN_PROBE} — and a business agent's {@code LANDSCAPE} —
 * is always worked out and, when there is one, always has a slot: it displaces the lowest-ranked other move. Before,
 * the probe was worked out only when fewer than three moves stood, and in SES-00000995 it never once was.
 *
 * <p><strong>The moves follow the topic</strong> (ADR-079 part 3, {@link TopicScope}). A move whose evidence was all
 * said before the conversation's current topic began ({@link Topic#since()}) — its quotes' turns, a contradiction's
 * turns — or that rests on an ask raised before the shift ({@link Topic#shiftedAt()}): an unrecorded-words ask, a
 * matched experience, a facet or vision ask, a Helix request — is not directed while the new topic stands, in the
 * moves or in {@code say}. The next one of its kind that belongs takes its place. A move of the new topic is about a
 * new object, so it gets its full {@code set-aside-after} turns; a move about an object already shown keeps its count
 * across the shift.
 *
 * <p><strong>A move steps aside.</strong> A move the agent was shown and did not act on through
 * {@code set-aside-after} of its own turns (three) is set aside for the rest of the conversation, and the next one of
 * its kind, or the next kind, takes its place. SES-00001000 was sent SUG-00000924's {@code HELIX_SUGGESTS} on 260
 * syncs: the move stood until an outcome was recorded from the conversation, Nawaar never recorded one, and so every
 * sync's answer carried the same move. A move is known by its kind and its primary object (the first ref, a facet's
 * code, a landscape gap's id, the words an unrecorded-words ask quotes); when each was first shown, counted in the
 * agent's turns, travels in the {@code EDRAKQI_TURN} payload as {@code shown}, so a restart remembers it. A topic shift
 * forgets none of it (24 October 2026): until then every shift wiped the counts, and in SES-00001000 and SES-00001001
 * the moves Nawaar had let pass came back after each shift. An object set aside returns only when something new
 * happens to it, which makes it a new object — a new contradiction, a new ask for new words. And a kind that has had
 * {@code kind-rests-after} of its moves set aside (eight) rests for the rest of the conversation, so no stream of new
 * objects of one kind holds a slot for ever. A blocking intervention ({@code ANSWER_INTERVENTION}) holds until it is
 * answered, and {@code CLOSE_WELL} answers the person's latest words or the picture's being complete: neither steps
 * aside.
 *
 * <p><strong>What a hand-back carries.</strong> A move with a tool carries every required argument of it
 * ({@link HandBack}): what the record gives, filled in {@code args}; what only the person can say, or the agent's own
 * request id, named in {@code toFill} with what to fill it from, and said in {@code why}.
 *
 * <p><strong>A hot path.</strong> Hundreds of syncs a conversation: no model is asked here. The moves are read from
 * what is already on the record (the session's interventions, its turns, the proposals from it) and from what
 * {@link NextMoveGround} read earlier off the sync's thread. The sync waits at most {@code budget}; past it, the
 * answer carries the last turn already worked out, the overrun is counted, and the turn being worked out lands on
 * the next sync.
 *
 * <p><strong>On the record when it changes.</strong> The turn is written to the session's log as an
 * {@code EDRAKQI_TURN} event only when the agenda changed, so the Agent conversations page shows "EdrakQi: …" after
 * the person's words; its sequence is the turn's {@code agendaVersion}.
 *
 * <p>EdrakQi directs the agent; it never proposes or confirms for anyone, never puts words in the person's mouth (a
 * quote is the person's, verbatim from the conversation's turns), and names an experience only within the session's
 * clearance.
 */
@Component
public class SyncNextMove {

    private static final Logger log = LoggerFactory.getLogger(SyncNextMove.class);

    public static final String PROPOSE_UNRECORDED = "PROPOSE_UNRECORDED";
    public static final String RESOLVE_CONTRADICTION = "RESOLVE_CONTRADICTION";
    public static final String LANDSCAPE = "LANDSCAPE";
    public static final String USE_EXPERIENCE = "USE_EXPERIENCE";
    public static final String EXPERT_PAIN_PROBE = "EXPERT_PAIN_PROBE";
    public static final String FILL_FACET = "FILL_FACET";
    public static final String HELIX_SUGGESTS = "HELIX_SUGGESTS";
    public static final String VISION_EVIDENCE = "VISION_EVIDENCE";
    public static final String ANSWER_INTERVENTION = "ANSWER_INTERVENTION";
    public static final String CLOSE_WELL = "CLOSE_WELL";
    /** ADR-088: the conversation's pains stand and no experience is in play: ask for the experience. */
    public static final String PROPOSE_EXPERIENCE = "PROPOSE_EXPERIENCE";
    /** ADR-088: a pain of the conversation's stands with nothing the person said removing it: ask for the solution. */
    public static final String PROPOSE_SOLUTION = "PROPOSE_SOLUTION";
    /** Helix weighed a pain of the conversation's and named pains like it: ask whether one says it better. */
    public static final String RECOGNISE_SIMILAR_PAIN = "RECOGNISE_SIMILAR_PAIN";
    /**
     * Helix judged a pain of the conversation's core and named experiences built elsewhere to remove it: ask the person
     * to confirm whether theirs is the pain identified and resolved there (owner, 6 November 2026).
     */
    public static final String RESOLVED_ELSEWHERE = "RESOLVED_ELSEWHERE";
    /**
     * Helix weighed a pain of the conversation's, still proposed, and did not judge it both real and core: ask the
     * person to say more or reword it, so it is weighed again (the owner's ruling of 9 November 2026, ADR-103
     * amendment 1: Helix's weighing, real and core, is what confirms a pain an agent brought).
     */
    public static final String STRENGTHEN_PAIN = "STRENGTHEN_PAIN";
    /**
     * A pain of the conversation's is held back for a persona nobody confirmed, and Helix suggested its definition: tell
     * the person how Helix describes that audience and, if they agree, confirm it (the owner's ruling of 9 November
     * 2026, ADR-103 amendment 1a: "let Helix suggest the persona, to be confirmed by Labeeb, Nawaar, or the EdrakQi
     * console").
     */
    public static final String CONFIRM_PERSONA = "CONFIRM_PERSONA";
    /** How many of Helix's similar pains a RESOLVED_ELSEWHERE names. */
    static final int SIMILAR_NAMED = 3;
    /**
     * ADR-100 part A: Helix challenged a pain of a business agent's conversation (or offered an alternative or an
     * experiment) and EdrakQi checked it against its memory: put the question to the expert.
     */
    public static final String INVESTIGATE = "INVESTIGATE";
    /** How many of Helix's built experiences a PROPOSE_EXPERIENCE names. */
    static final int BUILT_NAMED = 5;
    /**
     * ADR-012 amendment 1: an experience this conversation proposed that no decision explains yet: ask the person why it
     * should work this way, and record their reasons as a decision.
     */
    public static final String EXPLAIN_REASONING = "EXPLAIN_REASONING";
    /** ADR-088: a negotiation offered to this agent awaits its answer, or its people's decision: answer it. */
    public static final String NEGOTIATION_RESPOND = "NEGOTIATION_RESPOND";
    /** ADR-091: the linked person left something open in another conversation: tell them, and go on from it. */
    public static final String RESUME_INITIATION = "RESUME_INITIATION";
    /** How many of the agent's turns a RESUME_INITIATION stands: once, then it is said (ADR-091). */
    static final int RESUME_ONCE = 1;
    /** A NEGOTIATION_RESPOND's mark for a decision request, beside {@code ROUND <n>} for an offer. */
    static final String DECISION = "DECISION";
    /**
     * A PROPOSE_UNRECORDED move's mark when the person described a solution and no pain of the topic is on record: the
     * pain it removes is asked for first, since a solution answers a pain ({@code painRef}).
     */
    public static final String PAIN_FIRST = "PAIN_FIRST";
    /** The {@code shown} entry counting how many times a set-aside facet came back: {@code @round|<key>}. */
    static final String ROUND_MARK = "@round|";

    static final int MOST_MOVES = 3;
    /** The {@code shown} entry saying which topic version the counts are for; never a move's key. */
    static final String TOPIC_MARK = "@topic";
    /** How many of the person's turns on the topic a scope-closing CLOSE_WELL cites. */
    private static final int CLOSING_CITES = 12;
    /** A CLOSE_WELL's {@code closing}: the person closed the scope, the picture is complete, or they ask what next. */
    public static final String SCOPE = "SCOPE";
    public static final String COMPLETE = "COMPLETE";
    public static final String ANSWER_NEXT = "ANSWER_NEXT";
    /** The fewest of the person's own turns a conversation has before its picture may be called complete. */
    static final int SUBSTANCE_TURNS = 3;
    /** The {@code shown}-derived mark that a kind rests: {@code <KIND>|*}. */
    static final String RESTS = "|*";
    private static final Set<AgentClass> CUSTOMERS = Set.of(AgentClass.ENTERPRISE_AGENT,
            AgentClass.HUMAN_MEDIATED_AGENT);
    /** How many of the agent's latest turns are read for whether it already named an experience to the person. */
    private static final int AGENT_TURNS_READ = 60;
    private static final int QUOTE_SAID = 160;
    private static final Set<AgentClass> RELATIONSHIPS = Set.of(AgentClass.ENTERPRISE_AGENT,
            AgentClass.HUMAN_MEDIATED_AGENT, AgentClass.BUSINESS_AGENT);

    private final AgentSessionRepository sessions;
    private final AgentSessionService speaker;
    private final DirectedSessionRepository directed;
    private final ObjectProvider<UnrecordedWordsPrompt> unrecorded;
    private final NextMoveGround ground;
    private final ObjectProvider<ConversationDigests> digests;
    private final ObjectProvider<ExpertPains> expertPains;
    private final ObjectProvider<ServiceLandscapes> landscapes;
    private final ObjectProvider<ConversationTopics> topics;
    /** Which pain is the core pain (ADR-088); none in a test that builds this by hand: then by id. */
    private ObjectProvider<com.isc.edrak.pain.CorePain> corePain;
    /** What the linked person left open elsewhere (ADR-091); none in a test that builds this by hand: never resumed. */
    private ObjectProvider<OpenInitiations> initiations;
    /** What Helix said of the conversation's pains (ADR-053 amendment 2); none in a test that builds this by hand. */
    private ObjectProvider<PainHelixWeights> painWeights;
    private ObjectProvider<com.isc.edrak.pain.HelixConfirmsPains> helixConfirms;
    /** The experiences this conversation proposed that nothing explains (ADR-012 amendment 1); none by hand: not asked. */
    private ObjectProvider<UnexplainedExperiences> unexplained;
    /** What retired from the conversation (audit item 6B); none in a test that builds this by hand: rotation only. */
    private ObjectProvider<MoveRetirement> retirement;
    /** Helix's challenges, checked against memory (ADR-100 part A); none in a test that builds this by hand. */
    private ObjectProvider<com.isc.edrak.challenge.ChallengeAssessments> challenges;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final NextMoveProperties properties;
    private final Counter overruns;
    private final Counter recorded;
    private final Timer latency;

    /**
     * The last agenda per session: its hash, the sequence that recorded it, and the turn — whose moves carry what
     * caused them, and which links the agenda before (audit backlog item 6) — null after a restart, when the log
     * gives the hash and the sequence and {@code causes} what each move was caused by, by {@link MoveCauses#identity}.
     */
    private record Last(String agenda, long sequence, EdrakQiTurn turn, Long previousSequence,
                        Map<String, List<EdrakQiTurn.Cause>> causes) {

        Last(String agenda, long sequence, EdrakQiTurn turn) {
            this(agenda, sequence, turn, turn == null ? null : turn.previousAgendaVersion(), Map.of());
        }
    }

    /** What caused each move, and which agenda the new one replaced (audit backlog item 6). */
    private final MoveCauses causes;

    private final Map<String, Last> last = new ConcurrentHashMap<>();
    /** Per session: each move shown, by {@link #key}, and how many turns the agent had taken when it first was. */
    private final Map<String, Map<String, Integer>> shown = new ConcurrentHashMap<>();
    /** One working-out at a time per session: a sync that arrives meanwhile waits on the same one. */
    private final Map<String, CompletableFuture<EdrakQiTurn>> working = new ConcurrentHashMap<>();
    /** Per session: what the current topic version has already read of its turns and requests. */
    private final Map<String, TopicScope.Memo> scopes = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(4, runnable -> {
        var thread = new Thread(runnable, "edrak-next-move");
        thread.setDaemon(true);
        return thread;
    });

    /** Without the conversation's topic: every move belongs to it, as before ADR-079. */
    public SyncNextMove(AgentSessionRepository sessions, AgentSessionService speaker, DirectedSessionRepository directed,
                        ObjectProvider<UnrecordedWordsPrompt> unrecorded, NextMoveGround ground, JdbcTemplate jdbc,
                        ObjectMapper json, NextMoveProperties properties, MeterRegistry registry,
                        ObjectProvider<ConversationDigests> digests, ObjectProvider<ExpertPains> expertPains,
                        ObjectProvider<ServiceLandscapes> landscapes) {
        this(sessions, speaker, directed, unrecorded, ground, jdbc, json, properties, registry, digests, expertPains,
                landscapes, null);
    }

    /** As the application builds it: the moves follow the conversation's topic (ADR-079). */
    @Autowired
    public SyncNextMove(AgentSessionRepository sessions, AgentSessionService speaker, DirectedSessionRepository directed,
                        ObjectProvider<UnrecordedWordsPrompt> unrecorded, NextMoveGround ground, JdbcTemplate jdbc,
                        ObjectMapper json, NextMoveProperties properties, MeterRegistry registry,
                        ObjectProvider<ConversationDigests> digests, ObjectProvider<ExpertPains> expertPains,
                        ObjectProvider<ServiceLandscapes> landscapes, ObjectProvider<ConversationTopics> topics) {
        this.topics = topics;
        this.digests = digests;
        this.expertPains = expertPains;
        this.landscapes = landscapes;
        this.sessions = sessions;
        this.speaker = speaker;
        this.directed = directed;
        this.unrecorded = unrecorded;
        this.ground = ground;
        this.jdbc = jdbc;
        this.json = json;
        this.causes = new MoveCauses(jdbc, json);
        this.properties = properties;
        this.overruns = Counter.builder("edrak.sync.next_move.overruns")
                .description("Syncs whose next move was not worked out within the budget; the last one was carried")
                .register(registry);
        this.recorded = Counter.builder("edrak.sync.next_move.recorded")
                .description("EDRAKQI_TURN events written: the agenda a sync answered with changed")
                .register(registry);
        this.latency = Timer.builder("edrak.sync.next_move.latency")
                .description("What working out the sync's next move added to the sync").register(registry);
    }

    @Autowired(required = false)
    public void setCorePain(ObjectProvider<com.isc.edrak.pain.CorePain> corePain) {
        this.corePain = corePain;
    }

    @Autowired(required = false)
    public void setInitiations(ObjectProvider<OpenInitiations> initiations) {
        this.initiations = initiations;
    }

    @Autowired(required = false)
    public void setHelixConfirms(ObjectProvider<com.isc.edrak.pain.HelixConfirmsPains> helixConfirms) {
        this.helixConfirms = helixConfirms;
    }

    /** Whether Labeeb and Nawaar confirm Helix's suggested personas (ADR-103 amendment 1a); none: never offered. */
    private ObjectProvider<com.isc.edrak.persona.PersonaService> personas;

    @Autowired(required = false)
    public void setPersonas(ObjectProvider<com.isc.edrak.persona.PersonaService> personas) {
        this.personas = personas;
    }

    @Autowired(required = false)
    public void setPainWeights(ObjectProvider<PainHelixWeights> painWeights) {
        this.painWeights = painWeights;
    }

    @Autowired(required = false)
    public void setUnexplained(ObjectProvider<UnexplainedExperiences> unexplained) {
        this.unexplained = unexplained;
    }

    @Autowired(required = false)
    public void setRetirement(ObjectProvider<MoveRetirement> retirement) {
        this.retirement = retirement;
    }

    /** ADR-100 part C: the alternatives' switch and scoped launch, which JUDGE_ALTERNATIVES honours. */
    private ObjectProvider<com.isc.edrak.alternative.DesignAlternativeProperties> alternativeSwitch;

    @Autowired(required = false)
    public void setAlternativeSwitch(
            ObjectProvider<com.isc.edrak.alternative.DesignAlternativeProperties> alternativeSwitch) {
        this.alternativeSwitch = alternativeSwitch;
    }

    @Autowired(required = false)
    public void setChallenges(ObjectProvider<com.isc.edrak.challenge.ChallengeAssessments> challenges) {
        this.challenges = challenges;
    }

    /** A pain's competing hypotheses (ADR-102 part C); none in a test that builds this by hand: the move in line. */
    private ObjectProvider<com.isc.edrak.hypothesis.PainHypotheses> hypotheses;

    @Autowired(required = false)
    public void setHypotheses(ObjectProvider<com.isc.edrak.hypothesis.PainHypotheses> hypotheses) {
        this.hypotheses = hypotheses;
    }

    /** What was answered about a pain in any conversation (ADR-103 part A); none in a hand-built test. */
    private ObjectProvider<com.isc.edrak.pain.MoveAnswers> moveAnswers;

    @Autowired(required = false)
    public void setMoveAnswers(ObjectProvider<com.isc.edrak.pain.MoveAnswers> moveAnswers) {
        this.moveAnswers = moveAnswers;
    }

    /** The suggestions and question keys answered for these pains in any conversation; none when unread. */
    private com.isc.edrak.pain.MoveAnswers.Answered answeredAnywhere(AgentSession session,
                                                                     List<com.isc.edrak.challenge.ChallengeAssessments.Open> open) {
        var source = moveAnswers == null ? null : moveAnswers.getIfAvailable();
        if (source == null || open.isEmpty()) {
            return com.isc.edrak.pain.MoveAnswers.Answered.NONE;
        }
        try {
            var answered = source.answeredFor(open.stream().map(o -> o.assessment().painRef()).distinct().toList());
            var suggestions = new java.util.HashSet<>(answered.suggestions());
            suggestions.addAll(source.outcomeAnswered(open.stream().map(o -> o.assessment().suggestionRef())
                    .distinct().toList()));
            return new com.isc.edrak.pain.MoveAnswers.Answered(suggestions, answered.questionKeys());
        } catch (RuntimeException unread) {
            log.debug("{}: what was answered elsewhere was not read: {}", session.getPublicId(), unread.getMessage());
            return com.isc.edrak.pain.MoveAnswers.Answered.NONE;
        }
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }

    // ── the sync's answer ─────────────────────────────────────────────────

    /**
     * EdrakQi's turn for the answer to a sync that just committed, within the budget; null when there is nothing to
     * say, the switch is off, or the session is not a relationship an agent holds (a directed session has its
     * composer; the console's own chats are EdrakQi speaking).
     */
    public EdrakQiTurn afterSync(AgentSession session) {
        var turn = turnFor(session);
        // Audit backlog item 6: what caused each move, and the agenda before, travel under protocol 1.2; under 1.1 the
        // wire stays as it was — the stored EDRAKQI_TURN holds both whatever the protocol.
        return turn == null || com.isc.edrak.session.EdrakSelfDefinition.compact(session.getProtocolVersion()) ? turn
                : turn.plain();
    }

    private EdrakQiTurn turnFor(AgentSession session) {
        if (!properties.enabled() || session == null || !eligible(session)) {
            return null;
        }
        var id = session.getPublicId();
        var began = System.nanoTime();
        try {
            var future = working.compute(id, (k, running) -> running != null && !running.isDone() ? running
                    : CompletableFuture.supplyAsync(() -> workOut(id), workers));
            return future.get(properties.budget().toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            overruns.increment();
            var known = last.get(id);
            return known == null ? null : known.turn();
        } catch (ExecutionException | RuntimeException failed) {
            // The next move never fails the sync it answers.
            var cause = failed instanceof ExecutionException e && e.getCause() != null ? e.getCause() : failed;
            log.warn("{}: the next move was not worked out: {}", id, cause.getMessage());
            var known = last.get(id);
            return known == null ? null : known.turn();
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            latency.record(System.nanoTime() - began, TimeUnit.NANOSECONDS);
        }
    }

    private static boolean eligible(AgentSession session) {
        var version = session.getAgentVersion();
        return RELATIONSHIPS.contains(session.getAgentClass())
                && !(version != null && (version.startsWith("console/") || version.startsWith("conversation/")));
    }

    /** Works the turn out from the record, records it if the agenda changed, and keeps it as the last. */
    EdrakQiTurn workOut(String sessionPublicId) {
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null || directed.findBySessionPublicId(sessionPublicId).isPresent()) {
            return null;
        }
        ground.refreshIfDue(sessionPublicId);
        var experts = expertPains.getIfAvailable();
        if (experts != null) {
            experts.refreshIfDue(sessionPublicId);
        }
        var landscape = landscapes.getIfAvailable();
        if (landscape != null) {
            landscape.refreshIfDue(session);
        }
        var heard = lastHumanWords(session);
        var arabic = NextMoveCues.arabic(heard);
        var agentTurns = agentTurns(session);
        var topic = topicOf(session);
        var seen = shown.computeIfAbsent(sessionPublicId, k -> recordedShown(session));
        follow(seen, topic);
        var aside = setAside(seen, agentTurns, properties.unheededRestsAfter() > 0 && nothingProposed(session));
        var open = initiationsOf(session);
        var moves = moves(session, heard, new Pass(aside, scope(session, topic), topic, seen, agentTurns, open));
        var guard = NextMoveCues.undecided(heard);
        // ADR-091: what the person left open elsewhere is told in the live answer only — never written to the session's
        // log (decision 5) — and only once its telling is audited; unaudited, it is not told, and no resume is spent.
        List<Initiation> told = open.isEmpty() || (moves.isEmpty() && !guard) ? null : open;
        if (told != null && !disclosed(session, told)) {
            told = null;
            moves = withoutResumes(moves);
        }
        for (var m : moves) {
            if (FILL_FACET.equals(m.kind()) && aside.contains(key(m))) {
                // ADR-088: a facet set aside comes back once every other one was asked: shown afresh, its round
                // counted, so it steps aside again after its turns and the next one takes its place.
                seen.put(key(m), agentTurns);
                seen.merge(ROUND_MARK + key(m), 1, Integer::sum);
            } else if (rotates(m)) {
                seen.putIfAbsent(key(m), agentTurns);
            } else if (closesScope(m)) {
                // Sent once a topic: when it was first shown is what keeps it from coming back.
                seen.putIfAbsent(scopeKey(topic), agentTurns);
            }
        }
        if (moves.isEmpty() && !guard) {
            last.put(sessionPublicId, new Last("", 0L, null));
            return null;
        }
        var durable = withoutResumes(moves);
        if (durable.isEmpty() && !guard) {
            last.put(sessionPublicId, new Last("", 0L, null));
            return new EdrakQiTurn(say(moves, false, arabic), moves, 0L, told);
        }
        var durableSay = say(durable, guard, arabic);
        var agenda = agenda(durable, guard);
        var known = last.get(sessionPublicId);
        if (known == null) {
            known = recordedAgenda(session);
        }
        long sequence;
        Long previousSequence;
        List<NextMove> attributed;
        if (known != null && agenda.equals(known.agenda()) && known.sequence() > 0) {
            sequence = known.sequence();
            previousSequence = known.previousSequence();
            attributed = attributedAsRecorded(durable, known);
        } else {
            // Audit backlog item 6: each move says what caused it, and the agenda names the one it replaced.
            var previous = causes.previous(session);
            attributed = causes.attribute(session, durable, previous, topic != null);
            previousSequence = previous == null ? null : previous.sequence();
            var payload = new LinkedHashMap<String, Object>();
            payload.put("say", durableSay);
            payload.put("moves", attributed.stream().map(this::asMap).toList());
            payload.put("agenda", agenda);
            // The count of the session's agendas is the trace's (agendaNumber), never the wire's agendaVersion — a
            // sequence; a replay sends neither number under the other's name (TurnPayloads).
            payload.put(TurnPayloads.AGENDA_NUMBER, previous == null ? 1L : previous.version() + 1);
            payload.put(TurnPayloads.PREVIOUS_AGENDA_NUMBER, previous == null ? null : previous.version());
            payload.put(TurnPayloads.PREVIOUS_AGENDA_SEQUENCE, previousSequence);
            payload.put("language", arabic ? "ar" : "en");
            var shownNow = new java.util.TreeMap<>(seen);
            shownNow.keySet().removeIf(k -> k.startsWith(RESUME_INITIATION + "|"));
            payload.put("shown", shownNow);
            if (guard) {
                payload.put("guardrail", "UNDECIDED");
            }
            sequence = speaker.speak(sessionPublicId, SessionEventType.EDRAKQI_TURN, payload, null,
                    durable.stream().flatMap(m -> m.refs().stream()).distinct().limit(16).toList()).getSequence();
            recorded.increment();
        }
        // What a late or failed working-out falls back on is the durable turn: no initiations, no resumes.
        var turn = new EdrakQiTurn(durableSay, attributed, sequence, null, previousSequence);
        last.put(sessionPublicId, new Last(agenda, sequence, turn, previousSequence, Map.of()));
        if (durable.size() == moves.size() && told == null) {
            return turn;
        }
        // The live answer's resumes, never recorded, rest on what the person left open elsewhere (ADR-091).
        var live = new ArrayList<NextMove>(moves.size());
        var next = attributed.iterator();
        for (var m : moves) {
            live.add(RESUME_INITIATION.equals(m.kind()) ? m.withCausedBy(MoveCauses.unrecorded(m)) : next.next());
        }
        return new EdrakQiTurn(say(moves, guard, arabic), live, sequence, told, previousSequence);
    }

    /** The moves of an agenda already recorded, with what caused each as it was recorded (audit backlog item 6). */
    private static List<NextMove> attributedAsRecorded(List<NextMove> durable, Last known) {
        var recorded = new java.util.HashMap<String, List<EdrakQiTurn.Cause>>(known.causes());
        if (known.turn() != null) {
            known.turn().moves().forEach(m -> recorded.put(MoveCauses.identity(m), m.causedBy()));
        }
        return durable.stream().map(m -> m.withCausedBy(recorded.get(MoveCauses.identity(m)))).toList();
    }

    /** The moves without RESUME_INITIATION: what may be written to the session's log (ADR-091, decision 5). */
    static List<NextMove> withoutResumes(List<NextMove> moves) {
        return moves.stream().filter(m -> !RESUME_INITIATION.equals(m.kind())).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(NextMove move) {
        return json.convertValue(move, Map.class);
    }

    /** The last agenda this session's log holds, after a restart; null when none. */
    private Last recordedAgenda(AgentSession session) {
        var rows = jdbc.queryForList("select sequence, payload ->> 'agenda' as agenda, "
                + "payload ->> 'previousAgendaSequence' as previous from agent_session_event "
                + "where session_id = ? and event_type = ? order by sequence desc limit 1", session.getId(),
                SessionEventType.EDRAKQI_TURN.name());
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        var recorded = causes.previous(session);
        return new Last(String.valueOf(row.get("agenda")), ((Number) row.get("sequence")).longValue(), null,
                row.get("previous") == null ? null : Long.valueOf(String.valueOf(row.get("previous"))),
                recorded == null ? Map.of() : recorded.causes());
    }

    // ── the moves ─────────────────────────────────────────────────────────

    /**
     * What one working-out of the moves passes them through.
     *
     * @param aside      the moves set aside
     * @param scope      which moves belong to the current topic
     * @param topic      the current topic; null when it is not followed
     * @param seen       what was shown, and when, counted in the agent's turns (a scope-closing CLOSE_WELL included)
     * @param agentTurns how many turns the agent has taken
     * @param initiations what the linked person speaking left open elsewhere (ADR-091), read once for this pass; null
     *                    when not read for it
     */
    record Pass(Set<String> aside, TopicScope scope, Topic topic, Map<String, Integer> seen, int agentTurns,
                List<Initiation> initiations) {

        Pass(Set<String> aside, TopicScope scope, Topic topic, Map<String, Integer> seen, int agentTurns) {
            this(aside, scope, topic, seen, agentTurns, null);
        }
    }

    /** The open moves, one of each kind in priority order, at most three. */
    List<NextMove> moves(AgentSession session, String heard) {
        return moves(session, heard, Set.of());
    }

    /** The open moves, none of those set aside: one of each kind in priority order, at most three. */
    List<NextMove> moves(AgentSession session, String heard, Set<String> aside) {
        var topic = topicOf(session);
        return moves(session, heard, new Pass(aside, scope(session, topic), topic, new ConcurrentHashMap<>(),
                agentTurns(session)));
    }

    /** The open moves of the current topic, none of those set aside, fitted into three slots ({@link #fit}). */
    private List<NextMove> moves(AgentSession session, String heard, Pass pass) {
        // Audit item 6B: a move shown enough, or whose outcome is on the record, retires (recorded once) and the next
        // object of its kind takes its slot (MoveRetirement).
        pass = MoveRetirement.screen(retirement, session, pass);
        var aside = pass.aside();
        var events = interventions(session);
        var settled = settled(session);
        var reserving = Boolean.TRUE.equals(properties.reservedSlot());
        var out = new ArrayList<NextMove>();
        // The conversation's pains on the current topic: what a solution answers, so what is asked for first.
        var pains = painsHere(session, pass);
        // The person is leaving and nothing of what they described is filed: that comes before anything else.
        var closing = closeScope(session, pass, pains);
        addIfOpen(out, closing);
        addIfOpen(out, proposeUnrecorded(session, pass, pains));
        addIfOpen(out, resolveContradiction(session, settled, pass));
        // ADR-088: a negotiation that waits on this agent is where manufacturing comes together.
        addIfOpen(out, fresh(negotiationRespond(session, events), aside));
        // ADR-091: what the person speaking started elsewhere comes before anything new is asked of them — unless it
        // only awaits someone else: then there is nothing to ask, and it ranks last.
        var resume = resumeInitiation(session, pass);
        var resumeWaits = resume != null && awaits(resume);
        if (!resumeWaits) {
            addIfOpen(out, resume);
        }
        // ADR-012 amendment 1: an experience just proposed here is explained by the person while they are still here.
        addIfOpen(out, explainReasoning(session, pass));
        // Nawaar's conversation is breaking a domain down: the landscape's next gap comes before the experience.
        addIfOpen(out, landscape(session, NextMoveCues.arabic(heard), aside));
        var use = useExperience(session, events, pass);
        addIfOpen(out, use);
        // ADR-088: EdrakQi manufactures the experience from the core pain, and the person brings the solution.
        var whole = rawWeighings(session, pains);
        var weighed = withoutPlacedBuilt(session, whole);
        // ADR-103 amendment 1a: a pain held back for an audience nobody confirmed, whose definition Helix suggested —
        // nothing is manufactured on the pain until the audience is agreed, so it is asked before the experience.
        addIfOpen(out, confirmPersona(session, pass, pains));
        if (use == null) {
            addIfOpen(out, proposeExperience(session, events, pass, pains, weighed));
        }
        // 6 November 2026: Helix's weighing drives the next turn — is this the pain already resolved elsewhere?
        var resolved = resolvedElsewhere(session, pass, pains, whole, weighed, out);
        addIfOpen(out, resolved);
        var solution = proposeSolution(session, pass, pains);
        // RESOLVED_ELSEWHERE asks for the same pain's solution, with what was built elsewhere: it stands for both.
        if (solution == null || resolved == null || !resolved.refs().getFirst().equals(solution.refs().getFirst())) {
            addIfOpen(out, solution);
        }
        addIfOpen(out, judgeAlternatives(session, pass));
        // ADR-103 amendment 1: a pain Helix did not judge real and core stays proposed; the person is asked for more.
        addIfOpen(out, strengthenPain(session, pass, pains, whole));
        addIfOpen(out, recogniseSimilarPain(pass, pains, weighed));
        // ADR-100 part A: Helix's challenge to the expert's pain, checked against memory, is put to the expert.
        addIfOpen(out, investigate(session, pass, pains));
        if (reserving ? CUSTOMERS.contains(session.getAgentClass()) : out.size() < MOST_MOVES) {
            // A customer conversation's probe is always worked out: it has a slot of its own (fit). An offer is
            // recorded as it is made, so it is worked out only where it will be said.
            addIfOpen(out, fresh(expertPainProbe(session), aside));
        }
        addIfOpen(out, fillFacet(session, events, settled, pass));
        addIfOpen(out, helixSuggests(session, settled, pass));
        addIfOpen(out, visionEvidence(session, events, settled, pass));
        addIfOpen(out, answerIntervention(session, events));
        // A kind that has had enough of its moves set aside rests: no stream of new objects of it holds a slot. Never
        // the facets of an experience in play (ADR-088): they rotate instead, each a bounded number of rounds.
        out.removeIf(m -> rotates(m) && !FILL_FACET.equals(m.kind()) && !RESUME_INITIATION.equals(m.kind())
                && aside.contains(m.kind() + RESTS));
        // Nothing is left to put to the person: when the conversation has substance, the picture is complete, and that
        // closing leads — it answers "what happens next" too, so it is the one CLOSE_WELL.
        var complete = out.isEmpty() ? closeComplete(session, heard, pass) : null;
        if (complete != null) {
            out.add(complete);
        } else if (closing == null) {
            addIfOpen(out, closeWell(session, heard));
        }
        if (resumeWaits) {
            out.add(resume);
        }
        waitBehindHeld(out);
        if (!reserving) {
            return out.size() > MOST_MOVES ? List.copyOf(out.subList(0, MOST_MOVES)) : List.copyOf(out);
        }
        return fit(out, session.getAgentClass() == AgentClass.BUSINESS_AGENT
                ? List.of(LANDSCAPE, INVESTIGATE, EXPLAIN_REASONING, FILL_FACET)
                : List.of(EXPERT_PAIN_PROBE, EXPLAIN_REASONING, FILL_FACET));
    }

    /**
     * The three slots, in rank order. A blocking intervention and the closing answer are never displaced; the
     * reserved kind, when present, always has a slot; the rest take what is left by rank, so the reserved move
     * displaces the lowest-ranked of them — when higher-ranked moves fill the first two slots, it takes the last.
     */
    static List<NextMove> fit(List<NextMove> ranked, String reserved) {
        return fit(ranked, List.of(reserved));
    }

    /**
     * The three slots with several reserved kinds (ADR-088: the class's own, then the facets of an experience in
     * play). Chosen in this order — the held moves, each reserved kind in the order given, then the rest by rank —
     * and said in rank order. So a held move is never cut by a reserved one, and a reserved kind displaces only
     * ordinary moves.
     */
    static List<NextMove> fit(List<NextMove> ranked, List<String> reserved) {
        var chosen = new java.util.LinkedHashSet<NextMove>();
        ranked.stream().filter(SyncNextMove::held).forEach(m -> {
            if (chosen.size() < MOST_MOVES) {
                chosen.add(m);
            }
        });
        for (var kind : reserved) {
            ranked.stream().filter(m -> m.kind().equals(kind)).forEach(m -> {
                if (chosen.size() < MOST_MOVES) {
                    chosen.add(m);
                }
            });
        }
        for (var m : ranked) {
            if (chosen.size() < MOST_MOVES) {
                chosen.add(m);
            }
        }
        return ranked.stream().filter(chosen::contains).toList();
    }

    /**
     * ADR-091: a resume never stands above a blocking intervention or a closing. While one stands the resume is not
     * said at all — so it is not spent — and it comes on the sync after.
     */
    static void waitBehindHeld(List<NextMove> out) {
        if (out.stream().anyMatch(SyncNextMove::held)) {
            out.removeIf(m -> RESUME_INITIATION.equals(m.kind()));
        }
    }

    /** A move no other displaces: a blocking intervention, the closing answer. */
    private static boolean held(NextMove m) {
        return ANSWER_INTERVENTION.equals(m.kind()) || CLOSE_WELL.equals(m.kind());
    }

    // ── the topic ─────────────────────────────────────────────────────────

    /** The conversation's current topic; null when it is not followed (no topics, or the boundary switched off). */
    private Topic topicOf(AgentSession session) {
        var source = topics == null || !Boolean.TRUE.equals(properties.topicBoundary()) ? null
                : topics.getIfAvailable();
        if (source == null) {
            return null;
        }
        try {
            return source.current(session);
        } catch (RuntimeException failure) {
            // Following the topic never costs the sync its answer: every move belongs, as before.
            log.debug("{}: the topic was not read for the next move: {}", session.getPublicId(), failure.getMessage());
            return null;
        }
    }

    /** Which moves belong to the topic, with what this topic version has already read. */
    private TopicScope scope(AgentSession session, Topic topic) {
        if (topic == null || topic.opening()) {
            return TopicScope.WHOLE;
        }
        var memo = scopes.compute(session.getPublicId(), (k, known) -> known != null
                && known.version == topic.version() ? known : new TopicScope.Memo(topic.version()));
        if (memo.spans == null) {
            memo.spans = spansOf(session, topic);
        }
        return TopicScope.of(jdbc, session.getId(), topic, memo);
    }

    /**
     * Which turns belong to the topic, by the digest's rule (a subject the person went back to is the old topic's
     * group); null when they cannot be read, and the scope falls back to {@code since}. One indexed read per version.
     */
    private TopicSpans spansOf(AgentSession session, Topic topic) {
        var source = topics == null ? null : topics.getIfAvailable();
        if (source == null) {
            return null;
        }
        try {
            var spans = TopicSpans.of(source, session);
            // Read against another version than this memo's (a shift landed between the reads): not this topic's.
            return spans.since() == topic.since() ? spans : null;
        } catch (RuntimeException failure) {
            log.debug("{}: the topic's turns were not read for the next move: {}", session.getPublicId(),
                    failure.getMessage());
            return null;
        }
    }

    /**
     * The topic the counts were last read under: when the version moves, the mark moves with it, and every count is
     * kept. A move is known by its object, so a move of the new topic is about a new object and starts at nothing,
     * while one about an object the agent already let pass stays set aside (24 October 2026: until then a shift
     * wiped the counts, and SES-00001000's set-aside moves came back after every shift). A scope-closing CLOSE_WELL is
     * remembered by its version, as before.
     */
    static void follow(Map<String, Integer> seen, Topic topic) {
        if (topic == null) {
            return;
        }
        var counted = seen.getOrDefault(TOPIC_MARK, Topic.OPENING_VERSION);
        if (counted == topic.version()) {
            return;
        }
        seen.put(TOPIC_MARK, topic.version());
    }

    /**
     * The conversation moved (ADR-079): forget what the old topic read now, rather than on the next working-out, and
     * mark the counts of what was shown with the new version — kept, not forgotten. Published after the shift
     * committed, outside any transaction: a plain listener.
     */
    @EventListener
    public void onTopicShifted(ConversationTopicShifted shifted) {
        if (shifted == null || shifted.sessionPublicId() == null) {
            return;
        }
        scopes.remove(shifted.sessionPublicId());
        // The last agenda was the old topic's: a slow first working-out after the shift must not carry it.
        last.remove(shifted.sessionPublicId());
        var seen = shown.get(shifted.sessionPublicId());
        if (seen != null) {
            follow(seen, new Topic(shifted.subject(), "", shifted.since(), shifted.newVersion(), null,
                    Topic.Reason.PERSON_SAID, null));
        }
    }

    // ── a move steps aside ────────────────────────────────────────────────

    /** Whether a move steps aside once shown long enough: all but a blocking intervention and the closing answer. */
    static boolean rotates(NextMove m) {
        return !ANSWER_INTERVENTION.equals(m.kind()) && !CLOSE_WELL.equals(m.kind());
    }

    /**
     * What a move is known by across syncs: its kind and its primary object — a landscape gap's id, the words an
     * unrecorded-words ask quotes (an ask raised again for the same words is the same object), else its first ref —
     * and, for a facet, which facet (one experience lacks several, each its own move).
     */
    static String key(NextMove m) {
        var primary = LANDSCAPE.equals(m.kind()) && m.mark() != null ? m.mark()
                : PROPOSE_UNRECORDED.equals(m.kind()) && !m.quotes().isEmpty() ? "W" + words(m.quotes())
                : (NEGOTIATION_RESPOND.equals(m.kind()) || RESUME_INITIATION.equals(m.kind())
                        || CONFIRM_PERSONA.equals(m.kind())) && m.mark() != null
                ? first(m.refs()) + "@" + m.mark()
                : first(m.refs());
        var facet = FILL_FACET.equals(m.kind()) || HELIX_SUGGESTS.equals(m.kind()) ? facetOf(m) : "a facet";
        return m.kind() + "|" + primary + ("a facet".equals(facet) ? "" : "#" + facet);
    }

    /** Twelve hex of the folded words, in any order: the same words are the same object. */
    private static String words(List<String> quotes) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            quotes.stream().map(NextMoveCues::folded).sorted()
                    .forEach(q -> digest.update((q + "\n").getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * The moves shown while the agent took at least {@code set-aside-after} turns since: set aside. And each kind with
     * {@code kind-rests-after} or more of its moves set aside, as {@code <KIND>|*}: it rests.
     */
    Set<String> setAside(Map<String, Integer> seen, int agentTurns) {
        return setAside(seen, agentTurns, false);
    }

    /**
     * The same, and when the agent has proposed nothing from the conversation ({@code nothingProposed}), the
     * unrecorded-words asks rest after {@code unheeded-rests-after} of them stepped aside rather than
     * {@code kind-rests-after} (14 November 2026, SES-00001290: eight asks, each new words, none acted on).
     */
    Set<String> setAside(Map<String, Integer> seen, int agentTurns, boolean nothingProposed) {
        var after = properties.setAsideAfter();
        var out = new java.util.HashSet<String>();
        // ADR-091: a resume is said once — its object is the item as it stands, so a new standing is a new move.
        seen.forEach((k, at) -> {
            if (k.startsWith(RESUME_INITIATION + "|") && agentTurns - at >= RESUME_ONCE) {
                out.add(k);
            }
        });
        if (after <= 0) {
            return out;
        }
        var perKind = new java.util.HashMap<String, Integer>();
        seen.forEach((k, at) -> {
            // A resume is spent by its own rule, and never rests as a kind: a new standing is told again.
            if (!k.startsWith("@") && !k.startsWith(RESUME_INITIATION + "|") && agentTurns - at >= after) {
                out.add(k);
                var bar = k.indexOf('|');
                if (bar > 0) {
                    perKind.merge(k.substring(0, bar), 1, Integer::sum);
                }
            }
        });
        var rests = properties.kindRestsAfter();
        if (rests > 0) {
            perKind.forEach((kind, n) -> {
                if (n >= rests && !CLOSE_WELL.equals(kind) && !ANSWER_INTERVENTION.equals(kind)
                        && !FILL_FACET.equals(kind)) {
                    out.add(kind + RESTS);
                }
            });
        }
        var unheeded = properties.unheededRestsAfter();
        if (nothingProposed && unheeded > 0 && perKind.getOrDefault(PROPOSE_UNRECORDED, 0) >= unheeded) {
            out.add(PROPOSE_UNRECORDED + RESTS);
        }
        return out;
    }

    /**
     * Whether the agent has proposed nothing from this conversation: no {@code edrak.propose_*} call recorded for it,
     * and no testimony, solution, knowledge or transaction pattern naming it — the tables the unrecorded-words check
     * reads, each on its V120 index (a pain, a solution or a pattern leaves no {@code tool_invocation} row). A failure
     * to read counts as proposed: the usual rest applies.
     */
    private boolean nothingProposed(AgentSession session) {
        var id = session.getPublicId();
        try {
            return Boolean.TRUE.equals(jdbc.queryForObject("""
                    select not exists (select 1 from tool_invocation where session_public_id = ?
                                       and tool_name like 'edrak.propose\\_%')
                       and not exists (select 1 from pain_observation where session_public_id = ?)
                       and not exists (select 1 from solution_version where session_ref = ?)
                       and not exists (select 1 from knowledge_version where origin_ref = ?)
                       and not exists (select 1 from transaction_pattern_version where origin_ref = ?)""",
                    Boolean.class, id, id, id, id, id));
        } catch (RuntimeException unread) {
            log.debug("{}: proposals not read for the rest of unheeded asks: {}", session.getPublicId(),
                    unread.getMessage());
            return false;
        }
    }

    /** The move, unless it was set aside. */
    private static NextMove fresh(NextMove move, Set<String> aside) {
        return move == null || (rotates(move) && aside.contains(key(move))) ? null : move;
    }

    private int agentTurns(AgentSession session) {
        var n = jdbc.queryForObject("select count(*) from agent_session_turn where session_id = ? and role = 'AGENT'",
                Integer.class, session.getId());
        return n == null ? 0 : n;
    }

    /** What the session's last recorded turn says was shown, and when; empty before any, or after one without it. */
    private Map<String, Integer> recordedShown(AgentSession session) {
        var out = new ConcurrentHashMap<String, Integer>();
        var rows = jdbc.queryForList("select payload -> 'shown' as shown from agent_session_event "
                + "where session_id = ? and event_type = ? order by sequence desc limit 1", String.class,
                session.getId(), SessionEventType.EDRAKQI_TURN.name());
        if (rows.isEmpty() || rows.getFirst() == null) {
            return out;
        }
        try {
            if (json.readValue(rows.getFirst(), Map.class) instanceof Map<?, ?> m) {
                m.forEach((k, v) -> {
                    if (k != null && v instanceof Number n) {
                        out.put(String.valueOf(k), n.intValue());
                    }
                });
            }
        } catch (RuntimeException unreadable) {
            log.debug("{}: what was shown was not read back: {}", session.getPublicId(), unreadable.getMessage());
        }
        return out;
    }

    private static void addIfOpen(List<NextMove> out, NextMove move) {
        if (move != null) {
            out.add(move);
        }
    }

    /** One intervention on the session's log that a move may rest on. */
    record Said(long sequence, boolean requiresAck, boolean acknowledged, Map<String, Object> payload, Instant at) {

        String type() {
            return String.valueOf(payload.get("type"));
        }

        String standing() {
            return payload.get("institutionalContext") instanceof Map<?, ?> ic && ic.get("standing") != null
                    ? String.valueOf(ic.get("standing")) : "";
        }

        List<String> refs(String key) {
            return payload.get("institutionalContext") instanceof Map<?, ?> ic && ic.get(key) instanceof List<?> l
                    ? l.stream().map(String::valueOf).toList() : List.of();
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> detail() {
            return payload.get("detail") instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();
        }
    }

    /** The interventions the moves read, oldest first: one query on the session's own log. */
    @SuppressWarnings("unchecked")
    private List<Said> interventions(AgentSession session) {
        return jdbc.query("""
                        select sequence, requires_ack, acknowledged_at is not null as acked, payload::text as payload,
                               created_at
                        from agent_session_event
                        where session_id = ? and event_type = 'INTERVENTION'
                          and (payload ->> 'type' in ('PREVIOUS_EXPERIENCE', 'ACQUISITION_REQUEST', 'OFFER',
                                                      'DECISION_REQUEST')
                               or (payload ->> 'priority' = 'BLOCKING' and requires_ack and acknowledged_at is null))
                        order by sequence""",
                (rs, n) -> new Said(rs.getLong("sequence"), rs.getBoolean("requires_ack"), rs.getBoolean("acked"),
                        (Map<String, Object>) json.readValue(rs.getString("payload"), Map.class),
                        rs.getTimestamp("created_at") == null ? null : rs.getTimestamp("created_at").toInstant()),
                session.getId());
    }

    /**
     * 1. Words EdrakQi asked to be proposed that nothing proposed from the conversation holds: the newest of the
     * current topic, by the turn the words were said in ({@link UnrecordedWordsPrompt#stillUnproposed}). An ask whose quoted turns were all said before the topic began — or, when its turns cannot be
     * told, that was raised before the shift — is the old topic's.
     */
    private NextMove proposeUnrecorded(AgentSession session, Pass pass, List<PainHere> pains) {
        var aside = pass.aside();
        var prompt = unrecorded.getIfAvailable();
        if (prompt == null) {
            return null;
        }
        // SES-00000995: «للشباب اللي يلعبون الألعاب», asked for while the person designed surplus routing.
        var open = prompt.stillUnproposed(session.getPublicId()).stream().filter(o -> ofThisTopic(o, pass)).toList();
        if (open.isEmpty()) {
            return null;
        }
        if (pains.isEmpty()) {
            // Pain first (21 November 2026): a solution answers a pain, and no pain of this topic is on record. Labeeb's
            // founders describe what they want built; until then EdrakQi handed back the newest words — mostly
            // solutions, which cannot be proposed without a painRef (79 of 84 since 1 November) — and the pains it
            // heard (SES-00001304: «يواجهون صعوبة في العثور على أشخاص يشاركونهم الاهتمامات») never reached the agent.
            for (var o : open) {
                if (o.words().kind() == UnrecordedWords.Kind.PAIN) {
                    var move = fresh(unrecordedMove(o, pains), aside);
                    if (move != null) {
                        return move;
                    }
                }
            }
            for (var o : open) {
                if (o.words().kind() == UnrecordedWords.Kind.SOLUTION) {
                    var move = fresh(painFirst(session, o), aside);
                    if (move != null) {
                        return move;
                    }
                }
            }
        }
        for (var o : open) {
            var move = fresh(unrecordedMove(o, pains), aside);
            if (move != null) {
                return move;
            }
        }
        return null;
    }

    /**
     * An ask handed back as it was heard. A solution's {@code painRef} is filled when the topic holds one pain; with
     * several, the agent is told which it may name.
     */
    private static NextMove unrecordedMove(UnrecordedWordsPrompt.StillUnproposed open, List<PainHere> pains) {
        var words = open.words();
        var args = new LinkedHashMap<String, Object>(open.arguments() == null ? Map.of() : open.arguments());
        var why = "The person said this and nothing proposed from this conversation holds it ("
                + words.kind().name().toLowerCase(Locale.ROOT).replace('_', ' ') + "); propose it in their words.";
        if ("edrak.propose_solution".equals(words.tool()) && !args.containsKey("painRef")) {
            if (pains.size() == 1) {
                args.put("painRef", pains.getFirst().ref());
            } else if (pains.size() > 1) {
                why += " It answers one of this conversation's pains: name it as painRef ("
                        + String.join(", ", pains.stream().map(PainHere::ref).limit(5).toList()) + ").";
            }
        }
        // Every required field is named: what the ask holds is filled, what only the person can say is listed.
        return HandBack.of(PROPOSE_UNRECORDED, why, List.of(open.interventionId()),
                words.quotes().stream().map(q -> q.text()).toList(), words.tool(), args, null);
    }

    /**
     * The person described a solution and no pain of the topic is on record: the pain it removes is asked for first,
     * in the person's words, with {@code edrak.propose_pain}; the solution follows, naming it.
     */
    private static NextMove painFirst(AgentSession session, UnrecordedWordsPrompt.StillUnproposed open) {
        var words = open.words();
        var quotes = words.quotes().stream().map(q -> q.text()).toList();
        var arabic = quotes.stream().anyMatch(NextMoveCues::arabic);
        var args = new LinkedHashMap<String, Object>();
        args.put("sessionId", session.getPublicId());
        args.put("language", arabic ? "ar" : "en");
        if (words.domainCode() != null && !words.domainCode().isBlank()) {
            args.put("domain", words.domainCode());
        }
        if (words.experienceRef() != null && !words.experienceRef().isBlank()) {
            args.put("experienceRef", words.experienceRef());
        }
        var why = arabic
                ? "وصف الشخص ما يريد بناءه ولا ألم من هذه المحادثة مسجَّل بعد، والحل يجيب عن ألم (painRef). اسأله: أي "
                + "مشكلة يزيلها هذا، ولمن؟ واقترح جوابه عبر edrak.propose_pain بكلماته هو؛ ثم الحل، مسمّياً الـPAIN- الذي "
                + "يجيب عنه."
                : "The person described what they want built and no pain from this conversation is on record; a "
                + "solution answers a pain (painRef). Ask them what problem it removes, and for whom, and propose their "
                + "answer with edrak.propose_pain in their words; then the solution, naming the PAIN- it answers.";
        return HandBack.of(PROPOSE_UNRECORDED, why, List.of(open.interventionId()), quotes, "edrak.propose_pain", args,
                Map.of("statement", "the problem it removes, in the person's own words as they answer"), PAIN_FIRST,
                arabic);
    }

    /** Whether an ask's words belong to the current topic (its quoted turns, or else when it was raised). */
    private static boolean ofThisTopic(UnrecordedWordsPrompt.StillUnproposed open, Pass pass) {
        var refs = open.words().quotes().stream().map(q -> q.turnRef()).toList();
        return !(pass.scope().known(refs) ? pass.scope().saidBefore(refs)
                : pass.scope().interventionBefore(open.interventionId()));
    }

    /**
     * Whether words of the current topic that EdrakQi asked to be proposed are still not held by any proposal, set
     * aside or not. A set-aside ask is let pass, not answered: the person's words are still unrecorded. A failure to
     * read counts as words waiting, so the picture is never called complete on what was not read.
     */
    private boolean wordsWaiting(AgentSession session, Pass pass) {
        var prompt = unrecorded.getIfAvailable();
        if (prompt == null) {
            return false;
        }
        try {
            return prompt.stillUnproposed(session.getPublicId()).stream().anyMatch(open -> ofThisTopic(open, pass));
        } catch (RuntimeException unread) {
            log.debug("{}: unrecorded words not read for the complete picture: {}", session.getPublicId(),
                    unread.getMessage());
            return true;
        }
    }

    /**
     * What the conversation has settled, as the session may read it: one row read, nothing built (the digest is built
     * after syncs, off this path). Null when there is none, the switch is off, or it could not be read.
     */
    private Settled settled(AgentSession session) {
        var source = digests.getIfAvailable();
        if (source == null) {
            return null;
        }
        try {
            return source.settled(session, session.getClearance(), false);
        } catch (RuntimeException failure) {
            log.debug("{}: the digest was not read for the next move: {}", session.getPublicId(), failure.getMessage());
            return null;
        }
    }

    /**
     * 1b. Two answers of the person's to the same question that differ, the most recent, still open: the person has
     * not answered it (the digest then holds it resolved, and {@link Settled} no longer carries it), and no agent turn
     * after the later answer quotes both answers (or, when both are too short to tell apart, repeats the question).
     * Either way it is gone, and never offered again.
     */
    private NextMove resolveContradiction(AgentSession session, Settled settled, Pass pass) {
        var aside = pass.aside();
        if (settled == null || settled.contradictions().isEmpty()) {
            return null;
        }
        var withdrawn = withdrawnWith(session);
        for (var i = settled.contradictions().size() - 1; i >= 0; i--) {
            var c = settled.contradictions().get(i);
            if (c.earlier() == null || c.later() == null || c.turnRefs().isEmpty()) {
                continue;
            }
            if (pass.scope().saidBefore(c.turnRefs())) {
                // Both answers were the old topic's (SES-00000995: video prices, while the person spoke of surplus).
                continue;
            }
            if (settledByWithdrawal(c, withdrawn)) {
                // ADR-081 decision 5: the agent withdrew a proposal quoting the later answer ("not 400, about 300"):
                // that answer is the person's latest word on the point, and the agent already acted on it.
                continue;
            }
            if (askedSince(session, c)) {
                continue;
            }
            var move = fresh(new NextMove(RESOLVE_CONTRADICTION, "The person answered "
                    + quoted(clip(c.question(), 160)) + " twice, differently: first "
                    + quoted(clip(c.earlier().answer(), 160)) + ", later " + quoted(clip(c.later().answer(), 160))
                    + ". Ask once which holds, quoting both; do not choose for them.", c.turnRefs(),
                    List.of(c.earlier().answer(), c.later().answer()), null, null), aside);
            if (move != null) {
                return move;
            }
        }
        return null;
    }

    /** One of the person's words an agent quoted to withdraw or supersede a proposal (ADR-081): its turn, folded text. */
    record WithdrawnWith(String turnRef, String folded) {
    }

    /** The quotes of every proposal withdrawn from this conversation on the person's word (ADR-081), oldest first. */
    private List<WithdrawnWith> withdrawnWith(AgentSession session) {
        return jdbc.query("""
                        select q ->> 'turnRef', q ->> 'text' from proposal_withdrawal w,
                               jsonb_array_elements(case when jsonb_typeof(w.quotes) = 'array' then w.quotes
                                                         else '[]'::jsonb end) q
                         where w.session_public_id = ? order by w.created_at""",
                (rs, n) -> new WithdrawnWith(rs.getString(1),
                        rs.getString(2) == null ? "" : NextMoveCues.folded(rs.getString(2))),
                session.getPublicId());
    }

    /**
     * Whether a withdrawal settled the contradiction (ADR-081 decision 5): it quotes the later answer — its turn, or
     * its words held in the quote (or the quote's in it) — so the later answer is the person's latest to that point.
     * A contradiction with a newer answer than any quoted is not settled by it.
     */
    static boolean settledByWithdrawal(Settled.Contradiction c, List<WithdrawnWith> withdrawn) {
        if (withdrawn.isEmpty() || c.later() == null) {
            return false;
        }
        var turns = c.later().turnRefs() == null ? List.<String>of() : c.later().turnRefs();
        var later = NextMoveCues.folded(c.later().answer() == null ? "" : c.later().answer());
        return withdrawn.stream().anyMatch(w -> (w.turnRef() != null && turns.contains(w.turnRef()))
                || (later.length() >= 3 && !w.folded().isEmpty()
                && (w.folded().contains(later) || (w.folded().length() >= 8 && later.contains(w.folded())))));
    }

    /** Whether an agent turn after the contradiction's last turn already asked about it. */
    private boolean askedSince(AgentSession session, Settled.Contradiction c) {
        var since = jdbc.queryForList("select coalesce(max(sequence), 0) from agent_session_turn where session_id = ? "
                + "and turn_ref in (" + String.join(",", java.util.Collections.nCopies(c.turnRefs().size(), "?"))
                + ")", Long.class, concat(session.getId(), c.turnRefs()));
        var after = since.isEmpty() || since.getFirst() == null ? 0L : since.getFirst();
        var asked = jdbc.queryForList("select text from agent_session_turn where session_id = ? and role = 'AGENT' "
                + "and sequence > ? order by sequence limit " + AGENT_TURNS_READ, String.class, session.getId(), after)
                .stream().filter(t -> t != null).map(NextMoveCues::folded).toList();
        var earlier = NextMoveCues.folded(c.earlier().answer());
        var later = NextMoveCues.folded(c.later().answer());
        var tellable = earlier.length() >= 3 && later.length() >= 3;
        var question = NextMoveCues.folded(c.question() == null ? "" : c.question());
        return asked.stream().anyMatch(t -> tellable ? t.contains(earlier) && t.contains(later)
                : !question.isEmpty() && t.contains(question));
    }

    private static Object[] concat(Object first, List<String> rest) {
        var out = new Object[rest.size() + 1];
        out[0] = first;
        for (var i = 0; i < rest.size(); i++) {
            out[i + 1] = rest.get(i);
        }
        return out;
    }

    /**
     * Whether the person already answered this question in the conversation (a settled point or an undecided one):
     * EdrakQi does not direct the agent to ask it again. Folded words, one held in the other, or the same question by
     * the digest's own test ({@link Settled#sameQuestion}): a facet's question is
     * EdrakQi's wording, the agent asked it in its own (Labeeb, 16 November 2026, R4).
     */
    static boolean alreadyAnswered(Settled settled, String question) {
        if (settled == null || question == null) {
            return false;
        }
        var asked = NextMoveCues.folded(question);
        if (asked.length() < 8) {
            return false;
        }
        return java.util.stream.Stream.concat(settled.points().stream(), settled.undecided().stream())
                .map(p -> p.question() == null ? "" : NextMoveCues.folded(p.question()))
                .anyMatch(q -> q.length() >= 8 && (q.contains(asked) || asked.contains(q)))
                || java.util.stream.Stream.concat(settled.points().stream(), settled.undecided().stream())
                .anyMatch(p -> Settled.sameQuestion(p.question(), question));
    }

    /**
     * 2. A confirmed experience matching the conversation — EdrakQi's own match ({@code PREVIOUS_EXPERIENCE}, newest
     * first), then the agent's recalls — still confirmed and within the clearance, that nothing from the conversation
     * was proposed against and that the agent has not named to the person since.
     */
    private NextMove useExperience(AgentSession session, List<Said> events, Pass pass) {
        var aside = pass.aside();
        // Each experience by the latest time it was matched or recalled: one matched before the shift and recalled
        // again after it belongs to the new topic. Unknown times belong (MAX).
        var candidates = new LinkedHashMap<String, Instant>();
        for (var i = events.size() - 1; i >= 0; i--) {
            var e = events.get(i);
            if ("PREVIOUS_EXPERIENCE".equals(e.type()) && "CONFIRMED".equals(e.standing())
                    && !e.refs("knowledgeRefs").isEmpty()) {
                candidates.merge(e.refs("knowledgeRefs").getFirst(), e.at() == null ? Instant.MAX : e.at(),
                        SyncNextMove::later);
            }
        }
        var read = ground.of(session.getPublicId());
        var names = new LinkedHashMap<String, String>();
        if (read != null) {
            for (var r : read.recalled()) {
                candidates.merge(r.ref(), r.at() == null ? Instant.MAX : r.at(), SyncNextMove::later);
                names.putIfAbsent(r.ref(), r.name());
            }
        }
        candidates.values().removeIf(pass.scope()::raisedBefore);
        if (candidates.isEmpty()) {
            return null;
        }
        var proposedAgainst = proposedAgainst(session);
        var agentSaid = agentWords(session);
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        for (var ref : candidates.keySet()) {
            if (proposedAgainst.contains(ref) || aside.contains(USE_EXPERIENCE + "|" + ref)) {
                continue;
            }
            var name = ground.confirmedName(ref, clearance);
            if (name == null || named(agentSaid, ref, name)) {
                continue;
            }
            return new NextMove(USE_EXPERIENCE, "This conversation matches " + ref + " " + quoted(name)
                    + ", a confirmed experience: show it to the person and ask what is different for them. What "
                    + "they say is theirs to propose; the experience stays the enterprise's.",
                    List.of(ref), List.of(), null, null);
        }
        return null;
    }

    /**
     * 2b. A pain domain experts brought through Nawaar, close to this customer's problem (ADR-077): the agent asks
     * whether they meet it, in their own words — the experts' statement is data, quoted as such, never the person's.
     * Should they say so, their words are filed with {@code edrak.propose_pain} and {@code corroborates} naming the
     * pain (prepared in the move's args), so they stand on the experts' pain directly rather than waiting on a match
     * two speakers rarely reach.
     */
    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private NextMove expertPainProbe(AgentSession session) {
        var experts = expertPains.getIfAvailable();
        var probe = experts == null ? null : experts.probe(session);
        if (probe == null) {
            return null;
        }
        var pain = probe.pain();
        var args = new LinkedHashMap<String, Object>();
        args.put("sessionId", session.getPublicId());
        args.put("domain", pain.area());
        // Should the customer say they meet it, their words attach to this pain directly (ADR-077 open point 4).
        args.put("corroborates", pain.pain());
        return HandBack.of(EXPERT_PAIN_PROBE, ExpertPains.message(pain), List.of(pain.pain(), probe.interventionId()),
                List.of(), "edrak.propose_pain", args, Map.of(
                        "statement", "the customer's own words saying they meet it, verbatim from one of their turns",
                        "language", "the language the customer said it in: ar, ar-IQ or en"));
    }

    /**
     * 1c. The next gap in the area's service landscape, in a business agent's conversation (ADR-078): the first of
     * {@link ServiceLandscape#gaps} not set aside, as {@link ServiceLandscapes} last read it. Its words name the
     * services as the record names them, in the conversation's language — so its {@code why} is said in that language
     * too — and carry Helix's example as Helix's. A gap set aside is never offered again; a gap the expert's answer
     * closed is simply no longer found.
     */
    private NextMove landscape(AgentSession session, boolean arabic, Set<String> aside) {
        var source = landscapes.getIfAvailable();
        if (source == null || !source.drives(session)) {
            return null;
        }
        var read = source.of(session.getPublicId());
        if (read == null) {
            return null;
        }
        for (var gap : read.gaps()) {
            if (aside.contains(LANDSCAPE + "|" + gap.id())) {
                continue;
            }
            // Where the call starts, in the tool's own parameters only: the gap's id travels as the move's mark, and
            // the pattern or pain it is about as its refs. Helix's example is never pre-filled as inspiredBy: only
            // the expert's own description of it may cite it.
            var pattern = gap.kind() == ServiceLandscape.Kind.ISLAND || gap.kind() == ServiceLandscape.Kind.THIN_PATTERN;
            var args = new LinkedHashMap<String, Object>();
            args.put("sessionId", session.getPublicId());
            if (pattern) {
                args.put("domainCodes", List.of(read.area()));
                if (gap.kind() == ServiceLandscape.Kind.THIN_PATTERN) {
                    args.put("name", gap.names().getFirst());
                }
                args.put("serviceRefs", gap.serviceRefs());
            } else {
                args.put("domainCode", read.area());
            }
            var tool = pattern ? "edrak.propose_transaction_pattern" : "edrak.propose_service";
            return HandBack.of(LANDSCAPE, ServiceLandscape.say(gap, read.area(), arabic), gap.refs(), List.of(), tool,
                    args, pattern ? Map.of("name", "what the expert calls the handoff between the services",
                            "summary", "what changes hands, in one sentence, from the expert's words")
                            : Map.of("name", "what the expert calls the service"), gap.id(), arabic);
        }
        return null;
    }

    /** The experiences a pain or a solution from this conversation was proposed against. */
    private Set<String> proposedAgainst(AgentSession session) {
        var out = new LinkedHashSet<String>(jdbc.queryForList("select distinct experience_ref from pain_observation "
                + "where session_public_id = ? and experience_ref is not null", String.class, session.getPublicId()));
        out.addAll(jdbc.queryForList("select distinct experience_ref from solution_version "
                + "where session_ref = ? and experience_ref is not null", String.class, session.getPublicId()));
        return out;
    }

    /** The agent's latest turns to the person, folded for matching. */
    private List<String> agentWords(AgentSession session) {
        return jdbc.queryForList("select text from agent_session_turn where session_id = ? and role = 'AGENT' "
                        + "order by sequence desc limit " + AGENT_TURNS_READ, String.class, session.getId())
                .stream().filter(t -> t != null).map(NextMoveCues::folded).toList();
    }

    /** Whether the agent already named the experience to the person: its id, or its name whole. */
    static boolean named(List<String> agentSaid, String ref, String name) {
        var id = NextMoveCues.folded(ref);
        var called = name == null ? "" : NextMoveCues.folded(name);
        return agentSaid.stream().anyMatch(t -> t.contains(id) || (called.length() >= 4 && t.contains(called)));
    }

    /**
     * 3. The facet the experience in focus still lacks — the one EdrakQi last insisted on in this conversation
     * ({@code MISSING_FACETS v<n>}) — read from its readiness when {@link NextMoveGround} has, else as the insistence
     * named it. When that experience has nothing left to ask, the one insisted on before it.
     *
     * <p><strong>Insistence does not give up</strong> (ADR-088). A facet shown through {@code set-aside-after} of the
     * agent's turns gives way to the next missing one, as before; but once every missing facet has been set aside, the
     * one set aside longest ago comes back, and so on round the facets — each at most {@code facet-rounds} times in
     * one conversation (three), so one question is never repeated for ever. The kind never rests.
     */
    @SuppressWarnings("unchecked")
    private NextMove fillFacet(AgentSession session, List<Said> events, Settled settled, Pass pass) {
        var aside = pass.aside();
        var tried = new java.util.HashSet<String>();
        for (var i = events.size() - 1; i >= 0; i--) {
            var e = events.get(i);
            if (!"ACQUISITION_REQUEST".equals(e.type()) || !e.standing().startsWith("MISSING_FACETS")) {
                continue;
            }
            if (pass.scope().raisedBefore(e.at())) {
                // The newest insistence was about the old topic's experience; older ones are older still.
                return null;
            }
            var experience = e.detail().get("experienceRef") instanceof String s ? s
                    : e.refs("provenanceRefs").isEmpty() ? null : e.refs("provenanceRefs").getFirst();
            if (experience == null || !tried.add(experience)) {
                continue;
            }
            var read = ground.of(session.getPublicId());
            List<NextMoveGround.Facet> missing;
            if (read != null && read.facets().containsKey(experience)) {
                missing = read.facets().get(experience);
            } else if (e.detail().get("missing") instanceof List<?> named) {
                missing = named.stream().filter(m -> m instanceof Map<?, ?>).map(m -> (Map<String, Object>) m)
                        .map(m -> new NextMoveGround.Facet(str(m.get("code")), str(m.get("title")),
                                str(m.get("question")), str(m.get("requestRef")))).toList();
            } else {
                missing = List.of();
            }
            // A facet whose question the person already answered here is not asked again.
            missing = missing.stream().filter(m -> !alreadyAnswered(settled, m.question())).toList();
            // A structural facet already carried by a version proposed since, or one the agent cannot fill, is not
            // asked for: the readiness reads the latest confirmed version, and waiting for its confirmation held the
            // move for ever (SES-00001000). A money, trust, dispute, cost or business-model facet a transaction
            // pattern of the experience proposed since already carries is not asked for either (ADR-088).
            var drafted = read == null ? null : read.drafted().get(experience);
            var against = missing.stream().anyMatch(m -> "pain".equals(m.code())) ? proposedAgainst(session)
                    : Set.<String>of();
            var byPattern = missing.stream().anyMatch(m -> TXP_FIELDS.containsKey(m.code()))
                    ? carriedByPatterns(experience) : Set.<String>of();
            missing = missing.stream().filter(m -> !delivered(m.code(), drafted, experience, against)
                    && !byPattern.contains(m.code())).toList();
            // A facet shown and left unanswered through the agent's turns gives way to the next one; once all have,
            // they come round again, the one set aside longest ago first, each a bounded number of rounds.
            var of = experience;
            var facet = rotate(missing, m -> FILL_FACET + "|" + of + "#" + m.code(), aside, pass.seen(),
                    properties.facetRounds());
            if (facet == null) {
                continue;
            }
            var refs = new ArrayList<String>();
            refs.add(experience);
            if (facet.requestRef() != null) {
                refs.add(facet.requestRef());
            }
            var why = experience + " still has nothing on the record behind its facet " + facet.code()
                    + (facet.title() == null ? "" : " (" + facet.title() + ")") + ". Ask: " + quoted(facet.question())
                    + " — then propose what the person says, in their words";
            var more = missing.size() > 1 ? " " + (missing.size() - 1) + " more facet(s) after this one." : "";
            return facetHandBack(session, experience, facet, drafted, why, more, refs);
        }
        return null;
    }

    /**
     * Which facet is asked now (ADR-088): the first not set aside; else, once every one has been, the one set aside
     * longest ago that has not yet come back {@code rounds - 1} times; else none.
     */
    static <F> F rotate(List<F> missing, java.util.function.Function<F, String> keyOf, Set<String> aside,
                        Map<String, Integer> seen, int rounds) {
        F longest = null;
        var at = Integer.MAX_VALUE;
        for (var m : missing) {
            var key = keyOf.apply(m);
            if (!aside.contains(key)) {
                return m;
            }
            var back = seen == null ? 0 : seen.getOrDefault(ROUND_MARK + key, 0);
            var shownAt = seen == null ? 0 : seen.getOrDefault(key, 0);
            if (back + 1 < rounds && shownAt < at) {
                longest = m;
                at = shownAt;
            }
        }
        return longest;
    }

    /**
     * The facets a transaction pattern of the experience, proposed or confirmed, already carries (ADR-088,
     * {@code RecordEvidence}'s reading): its exchanges for business-model, its money flow or settlement for
     * money-flow, its trust rules, its dispute rules, its risk carriers for cost-owners. One indexed read, only when
     * such a facet is missing.
     */
    private Set<String> carriedByPatterns(String experience) {
        try {
            var out = new java.util.HashSet<String>();
            jdbc.query("""
                            select bool_or(jsonb_array_length(v.exchanges) > 0) as exchanges,
                                   bool_or(coalesce(btrim(v.money_flow), '') <> ''
                                           or coalesce(btrim(v.settlement), '') <> '') as money,
                                   bool_or(cardinality(v.trust_rules) > 0) as trust,
                                   bool_or(cardinality(v.dispute_rules) > 0) as dispute,
                                   bool_or(jsonb_array_length(v.risk_carriers) > 0) as risk
                            from transaction_pattern_version v join transaction_pattern p on p.id = v.pattern_id
                            where v.experience_refs @> array[?]::text[] and v.state in ('PROPOSED', 'CONFIRMED')
                              and p.archived_at is null""",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                        if (rs.getBoolean("exchanges")) {
                            out.add("business-model");
                        }
                        if (rs.getBoolean("money")) {
                            out.add("money-flow");
                        }
                        if (rs.getBoolean("trust")) {
                            out.add("trust");
                        }
                        if (rs.getBoolean("dispute")) {
                            out.add("dispute");
                        }
                        if (rs.getBoolean("risk")) {
                            out.add("cost-owners");
                        }
                    }, experience);
            return out;
        } catch (RuntimeException unread) {
            log.debug("The patterns of {} were not read for its facets: {}", experience, unread.getMessage());
            return Set.of();
        }
    }

    /** The services the experience runs through, as their latest live versions name it. */
    private List<String> servicesOf(String experience) {
        try {
            return jdbc.queryForList("""
                    select distinct s.public_id from business_service s
                    join business_service_version v on v.service_id = s.id
                    where v.experience_refs @> array[?]::text[] and v.state in ('PROPOSED', 'CONFIRMED')
                      and s.archived_at is null order by s.public_id limit 8""", String.class, experience);
        } catch (RuntimeException unread) {
            log.debug("The services of {} were not read: {}", experience, unread.getMessage());
            return List.of();
        }
    }

    /**
     * Which fields of {@code edrak.propose_experience} carry a structural facet (ECD-001's first six): the readiness
     * reads them from the experience's own version. {@code pain} is carried by a pain proposed in the person's words
     * and {@code journey} by an assembly; neither is a field here.
     */
    static final Map<String, List<String>> CARRIED_BY = Map.of(
            "outcome", List.of("desiredHumanOutcome", "desiredBusinessOutcome"),
            "personas", List.of("personaCodes"),
            "capabilities", List.of("capabilityRefs"),
            "principles", List.of("principleCodes"));

    /**
     * The facets a transaction pattern carries (ADR-088; {@code ExperienceFacets}, {@code RecordEvidence}), and the
     * fields of {@code edrak.propose_transaction_pattern} that carry each.
     */
    static final Map<String, List<String>> TXP_FIELDS = Map.of(
            "business-model", List.of("exchanges"),
            "money-flow", List.of("moneyFlow", "settlement"),
            "trust", List.of("trustRules"),
            "dispute", List.of("disputeRules"),
            "cost-owners", List.of("riskCarriers"));

    /** What to fill each transaction-pattern field from. */
    private static final Map<String, String> TXP_FIELD_FROM = Map.of(
            "exchanges", "who gives what to whom, and when, in the person's words: [{from, to, what, when}]",
            "moneyFlow", "where the money goes, in the person's words",
            "settlement", "how and when it settles, in the person's words",
            "trustRules", "what makes the parties trust each other, in the person's words",
            "disputeRules", "how a dispute ends, in the person's words",
            "riskCarriers", "who carries which risk, in the person's words: [{risk, carriedBy}]");

    /** What to fill each field that carries a structural facet from. */
    static final Map<String, String> FACET_FIELDS = Map.of(
            "desiredHumanOutcome", "the person's words: what is true for them when the pain is gone",
            "desiredBusinessOutcome", "the person's words: what success looks like for the business",
            "personaCodes", "who acts in it, as the person names them: persona codes the enterprise has defined "
                    + "(propose a new one with edrak.propose_persona)",
            "capabilityRefs", "the capabilities that perform each step, as ISC's register holds them: their registry "
                    + "ids, found with edrak.get_definitions (kind CAPABILITY). For a step ISC does not hold yet, a "
                    + "declared gap, gap.<short-name> in lower-case ASCII (e.g. gap.same-day-settlement). Never the "
                    + "person's description: confirming refuses it (CAPABILITY_REF_UNRESOLVED)",
            "principleCodes", "the Constitution's principles it answers to, as the person agrees: principle codes");

    /**
     * Whether a facet the readiness still reads as missing needs no more from this conversation: a structural one whose
     * fields the experience's latest version — confirmed or only proposed — already carries (a proposed version is
     * delivered; and if a confirmed one carries them, what is missing is no field of the agent's, such as the outcome's
     * metric), or the pain, once the person's pain was proposed against the experience here.
     */
    static boolean delivered(String code, NextMoveGround.Drafted drafted, String experience, Set<String> against) {
        if ("pain".equals(code)) {
            return against.contains(experience) || drafted != null && against.contains(drafted.code());
        }
        var fields = CARRIED_BY.get(code);
        return fields != null && drafted != null && fields.stream().allMatch(drafted.fields()::containsKey);
    }

    /**
     * The hand-back for a facet. A structural one is filled where the readiness reads it: the experience's own
     * fields, with {@code edrak.propose_experience} pre-filled from its latest version so the agent adds only the facet
     * (knowledge tagged with the facet never covered it, and SES-00001000's {@code outcome} move could not be
     * satisfied); the pain with {@code edrak.propose_pain}, the journey with {@code edrak.propose_assembly}. Any other
     * facet is knowledge tagged with it, every required argument named.
     */
    private NextMove facetHandBack(AgentSession session, String experience, NextMoveGround.Facet facet,
                                   NextMoveGround.Drafted drafted, String why, String more, List<String> refs) {
        var args = new LinkedHashMap<String, Object>();
        var from = new LinkedHashMap<String, String>();
        var fields = CARRIED_BY.get(facet.code());
        if (fields != null) {
            args.put("sessionId", session.getPublicId());
            if (drafted != null) {
                args.put("code", drafted.code());
                drafted.fields().forEach((k, v) -> {
                    if (!fields.contains(k)) {
                        args.put(k, v);
                    }
                });
            }
            fields.forEach(f -> from.put(f, FACET_FIELDS.get(f)));
            from.put("sourceQuotes", "the person's words on " + facet.code() + ", verbatim from their turns");
            var said = why + " with edrak.propose_experience: a new version of " + experience
                    + (drafted == null ? "" : " (" + drafted.code() + ", from v" + drafted.version() + ")")
                    + ", every other field as it stands, adding only " + String.join(" and ", fields)
                    + " from the person's words. Proposed, it counts: it need not wait for a confirmation." + more;
            return HandBack.of(FILL_FACET, said, refs, List.of(), "edrak.propose_experience", args, from,
                    facet.code(), false);
        }
        if ("pain".equals(facet.code())) {
            args.put("sessionId", session.getPublicId());
            args.put("experienceRef", experience);
            if (drafted != null && drafted.fields().get("domainCodes") instanceof List<?> domains) {
                args.put("domain", domains.getFirst());
            }
            return HandBack.of(FILL_FACET, why + " with edrak.propose_pain, naming " + experience + "." + more, refs,
                    List.of(), "edrak.propose_pain", args, null, facet.code(), false);
        }
        var txp = TXP_FIELDS.get(facet.code());
        if (txp != null) {
            // ADR-088: a confirmed transaction pattern of the experience covers this facet (RecordEvidence), and the
            // pattern is the real value; knowledge tagged with the facet was all the customer side was ever asked.
            args.put("sessionId", session.getPublicId());
            args.put("experienceRefs", List.of(experience));
            if (drafted != null && drafted.fields().get("domainCodes") != null) {
                args.put("domainCodes", drafted.fields().get("domainCodes"));
            }
            args.put("serviceRefs", servicesOf(experience));
            from.put("name", "what the person calls how value changes hands in " + experience);
            from.put("summary", "what is transacted, in one sentence, from the person's words");
            from.put("parties", "who takes part, as the person names them: [{role, description}]");
            txp.forEach(f -> from.put(f, TXP_FIELD_FROM.get(f)));
            from.put("sourceQuotes", "the person's words on " + facet.code() + ", verbatim from their turns");
            return HandBack.of(FILL_FACET, why + " as a transaction pattern of " + experience
                    + " with edrak.propose_transaction_pattern: who gives what to whom and when, when money moves, who "
                    + "carries the risk — the parties as the person names them. Once confirmed, one pattern can answer "
                    + "all of " + String.join(", ", TXP_FIELDS.keySet().stream().sorted().toList()) + "." + more, refs,
                    List.of(), "edrak.propose_transaction_pattern", args, from, facet.code(), false);
        }
        if ("journey".equals(facet.code())) {
            args.put("experience", experience);
            return HandBack.of(FILL_FACET, why + " as the journey with edrak.propose_assembly, step by step." + more,
                    refs, List.of(), "edrak.propose_assembly", args, Map.of(
                            "steps", "the steps the person describes for " + experience + ", start to finish: who "
                                    + "acts, the chapter, the action in their words, what each step needs and brings "
                                    + "about, and for a step that removes one of the experience's pains, the pain "
                                    + "(removes: PAIN-…) and how it removes it (removesHow)",
                            "success", "what the person says is true when it has worked"),
                    facet.code(), false);
        }
        args.put("sessionId", session.getPublicId());
        args.put("concepts", List.of(ExperienceFacets.EXPERIENCE_TAG_PREFIX + experience,
                ExperienceFacets.TAG_PREFIX + facet.code()));
        if (drafted != null && drafted.fields().get("domainCodes") != null) {
            args.put("domains", drafted.fields().get("domainCodes"));
        }
        if (facet.requestRef() != null) {
            args.put("answersRequest", facet.requestRef());
        }
        from.put("content", "the person's words on " + facet.code() + ", verbatim");
        from.put("sourceQuotes", "the person's words on " + facet.code() + ", verbatim from their turns");
        return HandBack.of(FILL_FACET, why + " with edrak.propose_knowledge, tagged with the facet." + more, refs,
                List.of(), "edrak.propose_knowledge", args, from, facet.code(), false);
    }

    /**
     * 3b. What Helix suggested in the conversation's background (ADR-053 amendment 3), as {@link NextMoveGround} last
     * read it: the first suggestion no outcome from this conversation answers yet — for a facet the experience still
     * lacks, with the question to ask, else experiences, pains or knowledge like this. Helix's view, said as Helix's:
     * the agent asks the person openly, and only what the person then says, in their words, is proposed — citing the
     * suggestion with {@code inspiredBy}; a suggestion the person does not recognise is recorded with
     * {@code edrak.suggestion_outcome}, and either way it is gone from the next turn.
     */
    private NextMove helixSuggests(AgentSession session, Settled settled, Pass pass) {
        var aside = pass.aside();
        var read = ground.of(session.getPublicId());
        if (read == null || read.helix().isEmpty()) {
            return null;
        }
        var requests = read.helix().stream().map(NextMoveGround.HelixSaid::enrichmentRef).toList();
        for (var h : read.helix()) {
            if (pass.scope().requestedBefore(h.enrichmentRef(), requests)) {
                // Asked about the old topic (SES-00000995: SUG-825…834, all games, while the person spoke of surplus).
                continue;
            }
            var known = HELIX_SUGGESTS + "|" + h.ref();
            if (aside.stream().anyMatch(k -> k.equals(known) || k.startsWith(known + "#"))) {
                // SES-00001000: shown and never acted on, it gives way to the next suggestion.
                continue;
            }
            if (h.facetCode() != null) {
                // A facet filled since Helix was asked is not asked about again.
                var missing = h.experienceRef() == null ? null : read.facets().get(h.experienceRef());
                if (missing != null && missing.stream().noneMatch(f -> h.facetCode().equals(f.code()))) {
                    continue;
                }
                var facet = ExperienceFacets.byCode(h.facetCode());
                var question = h.question() != null ? h.question() : facet == null ? null : facet.question();
                if (question == null || alreadyAnswered(settled, question)) {
                    continue;
                }
                var refs = new ArrayList<String>();
                refs.add(h.ref());
                if (h.experienceRef() != null) {
                    refs.add(h.experienceRef());
                }
                refs.add(h.enrichmentRef());
                var args = new LinkedHashMap<String, Object>();
                args.put("sessionId", session.getPublicId());
                var concepts = new ArrayList<String>();
                if (h.experienceRef() != null) {
                    concepts.add(ExperienceFacets.EXPERIENCE_TAG_PREFIX + h.experienceRef());
                }
                concepts.add(ExperienceFacets.TAG_PREFIX + h.facetCode());
                args.put("concepts", concepts);
                var drafted = h.experienceRef() == null ? null : read.drafted().get(h.experienceRef());
                if (drafted != null && drafted.fields().get("domainCodes") != null) {
                    args.put("domains", drafted.fields().get("domainCodes"));
                }
                args.put("inspiredBy", h.ref());
                return HandBack.of(HELIX_SUGGESTS, "Helix, an outside agent asked in this conversation's background, "
                        + "says experiences like " + (h.experienceRef() == null ? "this one" : h.experienceRef())
                        + " usually settle " + h.facetCode() + (facet == null ? "" : " (" + facet.title() + ")")
                        + " like this: " + quoted(clip(h.text(), 240)) + " (" + h.ref() + "). That is its view — not "
                        + "the person's words, not ISC's knowledge. Ask the person: " + quoted(question)
                        + " — and propose only what they say, in their words, citing " + h.ref() + " as inspiredBy. If "
                        + "they do not recognise it, record that with edrak.suggestion_outcome.",
                        refs, List.of(), "edrak.propose_knowledge", args, Map.of(
                                "content", "the person's own words on it, verbatim — never Helix's sentence",
                                "sourceQuotes", "the person's words, verbatim from their turns: inspiredBy needs "
                                        + "them"));
            }
            var refs = new ArrayList<String>();
            refs.add(h.ref());
            if (h.experienceRef() != null) {
                refs.add(h.experienceRef());
            }
            refs.add(h.enrichmentRef());
            return new NextMove(HELIX_SUGGESTS, "Helix, an outside agent asked in this conversation's background, "
                    + "suggests " + kindOf(h.kind()) + " seen elsewhere in the world: " + quoted(clip(h.text(), 240))
                    + " (" + h.ref() + "). That is its view — not the person's words, not ISC's knowledge. Ask the "
                    + "person openly whether anything like it is how it is for them; never offer it as fact. What they "
                    + "say in their words is theirs to propose, citing " + h.ref() + " as inspiredBy; if they do not "
                    + "recognise it, record that with edrak.suggestion_outcome.", refs, List.of(), null, null);
        }
        return null;
    }

    private static String kindOf(String kind) {
        return switch (kind == null ? "" : kind) {
            case "EXPERIENCE" -> "an experience like this";
            case "PAIN" -> "a pain people meet in experiences like this";
            case "TRANSACTION_PATTERN" -> "how value changes hands in experiences like this";
            default -> "something commonly known around experiences like this";
        };
    }

    /** 4. A vision statement asked here that nothing confirmed addresses yet, as far as the gate's query was read. */
    @SuppressWarnings("unchecked")
    private NextMove visionEvidence(AgentSession session, List<Said> events, Settled settled, Pass pass) {
        var aside = pass.aside();
        var read = ground.of(session.getPublicId());
        for (var e : events) {
            if (pass.scope().raisedBefore(e.at())) {
                continue;
            }
            if (!"ACQUISITION_REQUEST".equals(e.type())
                    || !e.standing().startsWith(com.isc.edrak.acquisition.FacetInsistence.VISION_STANDING)
                    || !(e.detail().get("vision") instanceof Map<?, ?> v)) {
                continue;
            }
            var vision = (Map<String, Object>) v;
            var code = str(vision.get("code"));
            var question = str(vision.get("question"));
            var experience = str(e.detail().get("experienceRef"));
            if (code == null || question == null || com.isc.edrak.acquisition.VisionAsks.WITHHELD.equals(question)
                    || alreadyAnswered(settled, question) || aside.contains(VISION_EVIDENCE + "|" + code)) {
                continue;
            }
            if (read != null && experience != null && read.unaddressed().containsKey(experience)
                    && !read.unaddressed().get(experience).contains(code)) {
                continue;
            }
            var tags = vision.get("tags") instanceof List<?> l ? l.stream().map(String::valueOf).toList()
                    : List.<String>of();
            var args = new LinkedHashMap<String, Object>();
            args.put("sessionId", session.getPublicId());
            args.put("concepts", tags);
            var refs = new ArrayList<String>();
            refs.add(code);
            if (experience != null) {
                refs.add(experience);
            }
            var drafted = read == null || experience == null ? null : read.drafted().get(experience);
            if (drafted != null && drafted.fields().get("domainCodes") != null) {
                args.put("domains", drafted.fields().get("domainCodes"));
            }
            return HandBack.of(VISION_EVIDENCE, "Higher management's vision " + code + " applies to "
                    + (experience == null ? "this conversation's experience" : experience)
                    + " and nothing confirmed addresses it yet. Ask: " + quoted(question)
                    + " — and only if the person agrees to record it, propose it in their words with these concepts.",
                    refs, List.of(), "edrak.propose_knowledge", args, Map.of(
                            "sourceQuotes", "the person's words on it, verbatim from their turns"));
        }
        return null;
    }

    /** 5. A BLOCKING intervention the agent has not acknowledged: the oldest. */
    private NextMove answerIntervention(AgentSession session, List<Said> events) {
        for (var e : events) {
            if (!"BLOCKING".equals(String.valueOf(e.payload().get("priority"))) || !e.requiresAck()
                    || e.acknowledged()) {
                continue;
            }
            var args = new LinkedHashMap<String, Object>();
            args.put("sessionId", session.getPublicId());
            args.put("sequence", e.sequence());
            return HandBack.of(ANSWER_INTERVENTION, "EdrakQi's " + e.type() + " (#" + e.sequence()
                    + ") holds this conversation until you read it and act on it: "
                    + clip(str(e.payload().get("message")), 240), List.of(str(e.payload().get("interventionId"))),
                    List.of(), "edrak.intervention_acknowledge", args, null);
        }
        return null;
    }

    /**
     * 6. The person asks what happens now ({@code closing: ANSWER_NEXT}): the truthful next step — what is on the
     * record from this conversation, who reviews it, no date, and no approval EdrakQi has not named.
     */
    private NextMove closeWell(AgentSession session, String heard) {
        if (!NextMoveCues.windingDown(heard)) {
            return null;
        }
        var proposals = proposals(session);
        var args = new LinkedHashMap<String, Object>();
        // EdrakQi's mark for which closing this is; there is no tool to call.
        args.put("closing", ANSWER_NEXT);
        return new NextMove(CLOSE_WELL, "The person asks what happens next. Tell them the truth: "
                + (proposals > 0 ? "what they said is on the record, and " + proposals + " proposal(s) from this "
                + "conversation wait for a person with authority to review them"
                : "what they said is on the record, and nothing from it is proposed yet — propose it before you say "
                + "anything is under review")
                + ". Promise no date, and mention no approval or permission EdrakQi has not named in this conversation.",
                List.of(), heard.length() <= 300 ? List.of(heard.strip()) : List.of(), null, args);
    }

    /**
     * 6c. The picture is complete ({@code closing: COMPLETE}), in any relationship conversation: nothing is left to put
     * to the person — every move of every kind was acted on, answered or set aside — the conversation has substance
     * (at least {@value #SUBSTANCE_TURNS} of the person's own turns, and something proposed from it), and what the
     * moves stand on has been read ({@link NextMoveGround}, and for a business agent the landscape), so an unread
     * ground is never taken for an empty one. Nor is it complete while words of the topic EdrakQi asked to be proposed
     * are held by no proposal: an ask set aside after the agent let it pass is not an ask answered. The agent offers to close: it summarises what is on the record, thanks
     * the person, and closes with {@code edrak.relationship_close} unless they want to add something.
     *
     * <p>SES-00001000 and SES-00001001 (Nawaar, 21–22 October 2026, 500 turns and more): nothing ever said the picture
     * was complete. A business agent's only closing was the answer to "what happens next", which needs the person to
     * ask it; and the agenda never ran dry, because its moves kept coming back. It runs dry now, and this is what it
     * says then.
     *
     * <p>SES-00001300 (Labeeb, 17 November 2026): five minutes in, with one knowledge proposal on record, the asks to
     * propose the person's solution and transaction pattern were set aside unanswered, the agenda ran dry, and this
     * said the picture was complete. The agent closed; the person was not finished, and it tried to resume 52 times.
     * The owner's ruling (13 November 2026): an agent closes only when the work is finished.
     */
    private NextMove closeComplete(AgentSession session, String heard, Pass pass) {
        if (ground.of(session.getPublicId()) == null) {
            return null;
        }
        var landscape = landscapes == null ? null : landscapes.getIfAvailable();
        if (landscape != null && landscape.drives(session) && landscape.of(session.getPublicId()) == null) {
            return null;
        }
        if (personsTurns(session) < SUBSTANCE_TURNS) {
            return null;
        }
        var proposals = onRecord(session);
        if (proposals == 0 || wordsWaiting(session, pass)) {
            return null;
        }
        var arabic = NextMoveCues.arabic(heard);
        var args = new LinkedHashMap<String, Object>();
        args.put("sessionId", session.getPublicId());
        args.put("mode", "CLOSE");
        // EdrakQi's mark for which closing this is, not a parameter of the tool.
        args.put("closing", COMPLETE);
        var why = arabic
                ? "اكتملت الصورة الآن: كل ما احتاجه إدراك عُرض على الشخص. اعرض عليه الختام: لخّص ما هو في السجل ("
                + proposals + " مقترح(ات) بانتظار المراجعة)، واشكره، واختم عبر edrak.relationship_close إلا إذا أراد "
                + "أن يضيف شيئاً. لا تعِد بموعد، ولا تذكر موافقة لم يسمّها إدراك."
                : "The picture is complete for now: everything EdrakQi needed was put to the person. Offer to close: "
                + "summarise what is on the record (" + proposals + " proposal(s) await review), thank them, and close "
                + "with edrak.relationship_close unless they want to add something. Promise no date, and mention no "
                + "approval EdrakQi has not named.";
        return HandBack.of(CLOSE_WELL, why, List.of(), List.of(), "edrak.relationship_close", args, null);
    }

    /** How many of the person's own turns the conversation holds. */
    private int personsTurns(AgentSession session) {
        var n = jdbc.queryForObject("select count(*) from agent_session_turn where session_id = ? and role = 'HUMAN' "
                + "and composed_by is null", Integer.class, session.getId());
        return n == null ? 0 : n;
    }

    /**
     * How many proposals are on the record from this conversation: every object its agent's proposing calls produced
     * (one per object, however many versions), or the pains and solutions observed in it when more.
     */
    private int onRecord(AgentSession session) {
        var called = jdbc.queryForObject("select count(distinct result_public_id) from tool_invocation "
                + "where session_public_id = ? and tool_name like 'edrak.propose%' and result_public_id is not null",
                Integer.class, session.getPublicId());
        return Math.max(called == null ? 0 : called, proposals(session));
    }

    /**
     * 6b. The person closes the scope — «خل نوقف هنا هذا MVP», "that's the MVP, phase two later" — or answers the
     * agent's goodbye («صح», «باي»), in a customer conversation, and nothing from the current topic is proposed yet:
     * the MVP is summarised in their words and proposed before the conversation ends. SES-00000995 ended that way
     * after 88 turns on surplus routing; the sync answered nothing for 25 syncs, the agent repeated the scope three
     * times, and nothing was filed. Said in the conversation's language, citing the person's turns since the topic
     * began. Sent once a topic version: it stands until the agent has had its turn, then never comes back.
     */
    private NextMove closeScope(AgentSession session, Pass pass, List<PainHere> pains) {
        if (!Boolean.TRUE.equals(properties.closeScope()) || !CUSTOMERS.contains(session.getAgentClass())) {
            return null;
        }
        var topic = pass.topic();
        var shownAt = pass.seen().get(scopeKey(topic));
        if (shownAt != null && pass.agentTurns() > shownAt) {
            return null;
        }
        String person = null;
        String agentBefore = null;
        for (var t : latestTurns(session)) {
            if (person == null && t.human()) {
                person = t.text();
            } else if (person != null && !t.human() && t.agent()) {
                agentBefore = t.text();
                break;
            }
        }
        if (person == null) {
            return null;
        }
        var closed = NextMoveCues.closesScope(person, properties.closingScope())
                || (agentBefore != null && NextMoveCues.saysGoodbye(agentBefore, properties.goodbye())
                && NextMoveCues.agrees(person, properties.agreeing()));
        if (!closed) {
            return null;
        }
        var since = topic == null ? 0L : topic.since();
        var from = topic == null || topic.shiftedAt() == null ? session.getOpenedAt() : topic.shiftedAt();
        if (proposedSince(session, from, since)) {
            return null;
        }
        var words = humanTurnsSince(session, since, CLOSING_CITES);
        var quote = person;
        for (var i = words.size() - 1; i >= 0; i--) {
            if (NextMoveCues.closesScope(words.get(i)[1], properties.closingScope())) {
                quote = words.get(i)[1];
                break;
            }
        }
        var refs = words.stream().map(w -> w[0]).filter(r -> r != null).toList();
        var arabic = NextMoveCues.arabic(quote) || NextMoveCues.arabic(person);
        var about = topic == null || topic.opening() || topic.subject() == null ? "" : " (" + topic.subject() + ")";
        var cited = String.join(arabic ? "، " : ", ", refs);
        var args = new LinkedHashMap<String, Object>();
        args.put("sessionId", session.getPublicId());
        // EdrakQi's mark for this closing, not a parameter of the tool.
        args.put("closing", SCOPE);
        if (pains.isEmpty()) {
            // Pain first (21 November 2026): the MVP is a solution, and a solution answers a pain (painRef). With none
            // of the topic on record, the pain the MVP removes is proposed first; SES-00001304 was asked for the MVP
            // as a solution with nothing it could name.
            var why = arabic
                    ? "أغلق الشخص النطاق " + quoted(clip(quote, QUOTE_SAID)) + ". لا شيء من هذا الموضوع" + about
                    + " مسجَّل بعد: اقترح أولاً الألم الذي يزيله الـMVP عبر edrak.propose_pain بكلماته هو، ثم لخّص الـMVP "
                    + "بكلماته واقترحه عبر edrak.propose_solution مسمّياً ذلك الـPAIN-، قبل أن تختم."
                    + (refs.isEmpty() ? "" : " كلماته عنه في الأدوار: " + cited + ".")
                    : "The person closed the scope (" + quoted(clip(quote, QUOTE_SAID)) + "). Nothing from this topic"
                    + about + " is recorded yet: first propose the pain the MVP removes with edrak.propose_pain, in "
                    + "their words; then summarise the MVP in their words and propose it with edrak.propose_solution, "
                    + "naming that PAIN-, before closing." + (refs.isEmpty() ? "" : " Their words on it are in turns "
                    + cited + ".");
            args.put("language", arabic ? "ar" : "en");
            return HandBack.of(CLOSE_WELL, why, refs, List.of(quote.strip()), "edrak.propose_pain", args, Map.of(
                    "statement", "the problem the MVP removes, in the person's own words"
                            + (refs.isEmpty() ? "" : " (" + String.join(", ", refs) + ")")), null, arabic);
        }
        var why = arabic
                ? "أغلق الشخص النطاق " + quoted(clip(quote, QUOTE_SAID)) + ". لا شيء من هذا الموضوع" + about
                + " مسجَّل بعد: لخّص الـMVP بكلماته هو واقترحه عبر edrak.propose_solution (والآلام التي سمّاها عبر "
                + "edrak.propose_pain) قبل أن تختم." + (refs.isEmpty() ? "" : " كلماته عنه في الأدوار: " + cited + ".")
                : "The person closed the scope (" + quoted(clip(quote, QUOTE_SAID)) + "). Nothing from this topic"
                + about + " is recorded yet: summarise the MVP in their words and propose it with "
                + "edrak.propose_solution (and the pains they named with edrak.propose_pain) before closing."
                + (refs.isEmpty() ? "" : " Their words on it are in turns " + cited + ".");
        if (pains.size() == 1) {
            args.put("painRef", pains.getFirst().ref());
        }
        return HandBack.of(CLOSE_WELL, why, refs, List.of(quote.strip()), "edrak.propose_solution", args, Map.of(
                "quotes", "the person's own words on the MVP, verbatim from their turns"
                        + (refs.isEmpty() ? "" : " (" + String.join(", ", refs) + ")")), null, arabic);
    }

    /** Whether a move is the scope-closing CLOSE_WELL. */
    static boolean closesScope(NextMove m) {
        return CLOSE_WELL.equals(m.kind()) && m.args() != null && SCOPE.equals(m.args().get("closing"));
    }

    /** Whether a move is the CLOSE_WELL that says the picture is complete. */
    static boolean completes(NextMove m) {
        return CLOSE_WELL.equals(m.kind()) && m.args() != null && COMPLETE.equals(m.args().get("closing"));
    }

    /** What a scope-closing CLOSE_WELL is remembered by in {@code shown}: once per topic version. */
    static String scopeKey(Topic topic) {
        return CLOSE_WELL + "|SCOPE#v" + (topic == null ? Topic.OPENING_VERSION : topic.version());
    }

    /** One of the conversation's latest turns. */
    private record Spoken(boolean human, boolean agent, String text) {
    }

    /** The conversation's latest few turns, newest first: the person's last words, and the agent's before them. */
    private List<Spoken> latestTurns(AgentSession session) {
        return jdbc.query("select role, composed_by, text from agent_session_turn where session_id = ? "
                        + "order by sequence desc limit 6",
                (rs, n) -> new Spoken("HUMAN".equals(rs.getString(1)) && rs.getString(2) == null,
                        "AGENT".equals(rs.getString(1)), rs.getString(3) == null ? "" : rs.getString(3)),
                session.getId());
    }

    /** The person's own latest turns since a sequence, oldest first, as {turnRef, text}. */
    private List<String[]> humanTurnsSince(AgentSession session, long since, int most) {
        var rows = new ArrayList<>(jdbc.query("select turn_ref, text from agent_session_turn where session_id = ? "
                        + "and role = 'HUMAN' and composed_by is null and sequence >= ? order by sequence desc limit ?",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2) == null ? "" : rs.getString(2)},
                session.getId(), (int) Math.min(since, Integer.MAX_VALUE), most));
        return rows.reversed();
    }

    /**
     * Whether anything was proposed from this conversation since the topic began: a pain (filed or observed), a
     * solution, or anything citing the person's words on this topic (knowledge among it). Read only when the person
     * closes the scope.
     */
    private boolean proposedSince(AgentSession session, Instant from, long since) {
        var at = java.sql.Timestamp.from(from == null ? Instant.EPOCH : from);
        var id = session.getPublicId();
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from pain_version where origin_ref = ? and proposed_at >= ?)
                    or exists (select 1 from pain_observation where session_public_id = ? and observed_at >= ?)
                    or exists (select 1 from solution_version where session_ref = ? and proposed_at >= ?)
                    or exists (select 1 from object_source_ref r
                                where r.created_by = ? and r.created_at >= ? and r.quote is not null
                                  and length(r.quote) >= 8
                                  and exists (select 1 from agent_session_turn t
                                               where t.session_id = ? and t.role = 'HUMAN' and t.sequence >= ?
                                                 and strpos(t.text, r.quote) > 0))""", Boolean.class,
                id, at, id, at, id, at, session.getSubject(), at, session.getId(),
                (int) Math.min(since, Integer.MAX_VALUE)));
    }

    private int proposals(AgentSession session) {
        var n = jdbc.queryForObject("select (select count(*) from pain_observation where session_public_id = ?) "
                + "+ (select count(*) from solution_version where session_ref = ?)", Integer.class,
                session.getPublicId(), session.getPublicId());
        return n == null ? 0 : n;
    }

    /** The person's latest words in the conversation, or empty. */
    private String lastHumanWords(AgentSession session) {
        var words = jdbc.queryForList("select text from agent_session_turn where session_id = ? and role = 'HUMAN' "
                + "order by sequence desc limit 1", String.class, session.getId());
        return words.isEmpty() || words.getFirst() == null ? "" : words.getFirst();
    }

    // ── manufacturing: the experience, the solution, the negotiation (ADR-088) ──

    /**
     * One pain of this conversation's, proposed or confirmed and live: filed here ({@code origin_ref}) or observed
     * here ({@code pain_observation}).
     *
     * @param experienceRef the experience a person's words placed it in here, or null
     * @param solved        whether a solution from this conversation answers it
     */
    record PainHere(String ref, String statement, String area, String experienceRef, boolean solved, Instant at) {
    }

    /**
     * The conversation's live pains on the current topic, the core pain first ({@link com.isc.edrak.pain.CorePain}):
     * what PROPOSE_EXPERIENCE and PROPOSE_SOLUTION stand on. One read; empty when it cannot be read.
     */
    List<PainHere> painsHere(AgentSession session, Pass pass) {
        List<PainHere> rows;
        try {
            var id = session.getPublicId();
            rows = jdbc.query("""
                            with here as (
                                select o.pain_public_id as ref, max(o.observed_at) as at, max(o.experience_ref) as exp
                                from pain_observation o where o.session_public_id = ? group by o.pain_public_id
                                union all
                                select p.public_id, max(v.proposed_at), null from pain_version v
                                join pain p on p.id = v.pain_id where v.origin_ref = ? group by p.public_id
                            )
                            select h.ref, max(h.at) as at, max(h.exp) as exp,
                                   (select v.statement from pain_version v where v.pain_id = p.id
                                     and v.state in ('PROPOSED', 'CONFIRMED') order by v.version desc limit 1)
                                       as statement,
                                   (select v.area_code from pain_version v where v.pain_id = p.id
                                     and v.state in ('PROPOSED', 'CONFIRMED') order by v.version desc limit 1)
                                       as area,
                                   exists (select 1 from solution_version s where s.session_ref = ?
                                           and s.pain_ref = h.ref) as solved
                            from here h join pain p on p.public_id = h.ref
                            where p.merged_into is null and p.archived_at is null
                              and exists (select 1 from pain_version v where v.pain_id = p.id
                                          and v.state in ('PROPOSED', 'CONFIRMED'))
                            group by h.ref, p.id
                            limit 40""",
                    (rs, n) -> new PainHere(rs.getString("ref"), rs.getString("statement"), rs.getString("area"),
                            rs.getString("exp"), rs.getBoolean("solved"),
                            rs.getTimestamp("at") == null ? null : rs.getTimestamp("at").toInstant()),
                    id, id, id);
        } catch (RuntimeException unread) {
            log.debug("{}: the conversation's pains were not read for the next move: {}", session.getPublicId(),
                    unread.getMessage());
            return List.of();
        }
        var kept = rows.stream().filter(r -> r.at() == null || !pass.scope().raisedBefore(r.at())).toList();
        var weigher = corePain == null ? null : corePain.getIfAvailable();
        if (weigher == null || kept.size() < 2) {
            return kept.stream().sorted(java.util.Comparator.comparing(PainHere::ref)).toList();
        }
        var order = weigher.ordered(kept.stream().map(PainHere::ref).toList());
        return kept.stream().sorted(java.util.Comparator.comparingInt(r -> order.indexOf(r.ref()))).toList();
    }

    /**
     * Whether an experience is in play in this conversation: one a pain or solution from it names, one proposed from
     * it, one EdrakQi insists on here (MISSING_FACETS) or matched to it (PREVIOUS_EXPERIENCE), a confirmed one its
     * agent recalled, or one the conversation was opened to continue (ADR-104). Then the agenda works on that experience rather than asking for another.
     */
    private boolean experienceInPlay(AgentSession session, List<Said> events) {
        if (!com.isc.edrak.session.continuity.Continuation.experiencesOf(session.getContext()).isEmpty()) {
            // Opened to continue an experience (ADR-104): enhance it, never ask for another.
            return true;
        }
        if (events.stream().anyMatch(e -> "PREVIOUS_EXPERIENCE".equals(e.type())
                || ("ACQUISITION_REQUEST".equals(e.type()) && e.standing().startsWith("MISSING_FACETS")))) {
            return true;
        }
        var read = ground.of(session.getPublicId());
        if (read != null && (!read.recalled().isEmpty() || !read.facets().isEmpty())) {
            return true;
        }
        var id = session.getPublicId();
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from tool_invocation where session_public_id = ?
                               and tool_name = 'edrak.propose_experience' and result_public_id is not null)
                    or exists (select 1 from pain_observation where session_public_id = ? and experience_ref is not null)
                    or exists (select 1 from solution_version where session_ref = ? and experience_ref is not null)""",
                Boolean.class, id, id, id));
    }

    /**
     * 2c. PROPOSE_EXPERIENCE (ADR-088): the person's pains are on the record from this conversation — or Helix
     * suggested experiences like this one — and no experience is in play. EdrakQi manufactures the experience from
     * the core pain, so it asks for it: what should happen for the person instead, in their words, with
     * {@code edrak.propose_experience}. Helix's experience is its view at 0.5: named, never pre-filled; the agent cites
     * it as {@code inspiredBy} only when the person's own description answers it. Once proposed, EdrakQi insists on the
     * new experience's facets (FILL_FACET).
     */
    private NextMove proposeExperience(AgentSession session, List<Said> events, Pass pass, List<PainHere> pains,
                                       Map<String, PainHelixWeights.Helix> weighed) {
        var read = ground.of(session.getPublicId());
        var helix = read == null ? List.<NextMoveGround.HelixSaid>of() : read.helix().stream()
                .filter(h -> "EXPERIENCE".equals(h.kind()) && h.facetCode() == null).toList();
        var requests = helix.stream().map(NextMoveGround.HelixSaid::enrichmentRef).toList();
        helix = helix.stream().filter(h -> !pass.scope().requestedBefore(h.enrichmentRef(), requests)).toList();
        if (pains.isEmpty() && helix.isEmpty()) {
            return null;
        }
        if (experienceInPlay(session, events)) {
            return null;
        }
        var objects = new ArrayList<String>();
        pains.forEach(p -> objects.add(p.ref()));
        helix.forEach(h -> objects.add(h.ref()));
        var primary = objects.stream().filter(o -> !pass.aside().contains(PROPOSE_EXPERIENCE + "|" + o)).findFirst()
                .orElse(null);
        if (primary == null) {
            return null;
        }
        var pain = pains.stream().filter(p -> p.ref().equals(primary)).findFirst()
                .orElse(pains.isEmpty() ? null : pains.getFirst());
        // 7 November 2026, SES-00001128: the first suggestion was set aside and the second became the move's object, but
        // the why still named the first. The suggestion named is the move's object when it is one.
        var suggestion = helix.stream().filter(h -> h.ref().equals(primary)).findFirst()
                .orElse(helix.isEmpty() ? null : helix.getFirst());
        var refs = new ArrayList<String>();
        refs.add(primary);
        if (pain != null && !refs.contains(pain.ref())) {
            refs.add(pain.ref());
        }
        if (suggestion != null && !refs.contains(suggestion.ref())) {
            refs.add(suggestion.ref());
        }
        var helixOnPain = pain == null ? null : weighed.get(pain.ref());
        var built = !offersBuilt(helixOnPain) ? List.<PainHelixWeights.Built>of()
                : helixOnPain.builtExperiences().stream().limit(BUILT_NAMED).toList();
        if (!built.isEmpty()) {
            if (helixOnPain.enrichmentRef() != null && !refs.contains(helixOnPain.enrichmentRef())) {
                refs.add(helixOnPain.enrichmentRef());
            }
            built.stream().map(PainHelixWeights.Built::ref).filter(r -> r != null && !refs.contains(r))
                    .forEach(refs::add);
        }
        var args = new LinkedHashMap<String, Object>();
        args.put("sessionId", session.getPublicId());
        if (pain != null && pain.area() != null) {
            args.put("domainCodes", List.of(pain.area()));
        }
        var why = new StringBuilder();
        if (pain != null) {
            why.append("The person's pain ").append(pain.ref()).append(' ')
                    .append(quoted(clip(pain.statement(), QUOTE_SAID))).append(" is on the record from this "
                            + "conversation").append(pains.size() > 1 ? ", the weightiest of its " + pains.size()
                            + " pains" : "").append(", and no experience is in play: EdrakQi manufactures the "
                            + "experience from the core pain. ");
        } else {
            why.append("No experience is in play in this conversation. ");
        }
        if (suggestion != null) {
            why.append("Helix, an outside agent, suggests an experience like this seen elsewhere: ")
                    .append(quoted(clip(suggestion.text(), 200))).append(" (").append(suggestion.ref())
                    .append(") — its view at 0.5, not the person's words, not ISC's knowledge. ");
        }
        if (!built.isEmpty()) {
            // 1 November 2026, SES-00001238: Helix had said the pain was core and that symptom-triage experiences
            // exist to remove it; the conversation was told "ISC has no existing health-care experience" twice.
            why.append("Helix, an outside agent, weighed this pain (").append(helixOnPain.enrichmentRef())
                    .append(") as core and names experiences built around the world to remove such a pain — its view "
                            + "at 0.5, not the person's words, not ISC's knowledge: ")
                    .append(String.join("; ", built.stream().map(SyncNextMove::builtLine).toList()))
                    .append(". Offer them to the person as what was built elsewhere, and ask whether one fits to "
                            + "adapt, or what they would want instead. ");
        }
        why.append("Ask the person what should happen for them instead — who takes part, what starts it, what they "
                + "are left with — and propose it with edrak.propose_experience in their words");
        if (!built.isEmpty()) {
            why.append(", citing the SUG- of the one they chose to adapt as inspiredBy only if their own description "
                    + "answers it");
        }
        if (suggestion != null) {
            why.append(", citing ").append(suggestion.ref()).append(" as inspiredBy only if their own description "
                    + "answers it after you asked openly");
        }
        why.append(". EdrakQi then asks for each facet it lacks.");
        return HandBack.of(PROPOSE_EXPERIENCE, why.toString(), refs, List.of(), "edrak.propose_experience", args,
                Map.of("sourceQuotes", "the person's own words describing it, verbatim from their turns"));
    }

    /** One built experience as a move names it: “name” (who, where, SUG-…). */
    static String builtLine(PainHelixWeights.Built b) {
        var about = new ArrayList<String>();
        if (b.who() != null && !b.who().isBlank()) {
            about.add(clip(b.who(), 80));
        }
        if (b.where() != null && !b.where().isBlank()) {
            about.add(clip(b.where(), 80));
        }
        if (b.ref() != null) {
            about.add(b.ref());
        }
        return quoted(clip(b.name(), 120)) + (about.isEmpty() ? "" : " (" + String.join(", ", about) + ")");
    }

    /**
     * Whether Helix's weighing of a pain offers the experiences built to remove it: it judged the pain core and named
     * some, and no experience is placed for the pain ({@link #weighings} takes them off a placed pain's weighing).
     */
    static boolean offersBuilt(PainHelixWeights.Helix helix) {
        return helix != null && Boolean.TRUE.equals(helix.core()) && !helix.builtExperiences().isEmpty();
    }

    /**
     * What Helix last said of each of the conversation's pains (PAIN_WEIGHT), merges followed. A pain an experience is
     * already placed for — a live edge to an experience, where it is felt or what removes it — keeps its weighing
     * without the experiences built elsewhere: the person already has an experience to work on. Two reads; empty when
     * nothing was weighed, or it cannot be read.
     */
    Map<String, PainHelixWeights.Helix> weighings(AgentSession session, List<PainHere> pains) {
        return withoutPlacedBuilt(session, rawWeighings(session, pains));
    }

    /** What Helix last said of each of the conversation's pains, whole: one read; empty when nothing can be read. */
    Map<String, PainHelixWeights.Helix> rawWeighings(AgentSession session, List<PainHere> pains) {
        var source = painWeights == null ? null : painWeights.getIfAvailable();
        if (source == null || pains.isEmpty()) {
            return Map.of();
        }
        try {
            return new LinkedHashMap<>(source.of(pains.stream().map(PainHere::ref).toList()));
        } catch (RuntimeException unread) {
            log.debug("{}: Helix's weighings were not read for the next move: {}", session.getPublicId(),
                    unread.getMessage());
            return Map.of();
        }
    }

    /** The weighings, a placed pain's without the experiences built elsewhere (see {@link #weighings}). */
    Map<String, PainHelixWeights.Helix> withoutPlacedBuilt(AgentSession session,
                                                           Map<String, PainHelixWeights.Helix> whole) {
        if (whole.isEmpty()) {
            return whole;
        }
        try {
            var out = new LinkedHashMap<>(whole);
            var placed = jdbc.queryForList("""
                    select distinct p.public_id from pain_relationship r join pain p on p.id = r.pain_id
                    where p.public_id = any(?) and r.state in ('PROPOSED', 'CONFIRMED')""", String.class,
                    (Object) out.keySet().toArray(String[]::new));
            placed.forEach(ref -> out.computeIfPresent(ref, (k, h) -> withoutBuilt(h)));
            return out;
        } catch (RuntimeException unread) {
            log.debug("{}: Helix's weighings were not read for the next move: {}", session.getPublicId(),
                    unread.getMessage());
            return Map.of();
        }
    }

    private static PainHelixWeights.Helix withoutBuilt(PainHelixWeights.Helix h) {
        return h.withoutBuilt();
    }

    /**
     * EXPLAIN_REASONING (ADR-012 amendment 1, 1 November 2026): an experience this conversation proposed, whose live
     * version no decision explains, proposed or confirmed. The critic holds that an experience whose reasoning was never
     * written down cannot be explained to the person it affects; the one who can say why it should work as it does is
     * the person here, now. So the agent asks, concretely — about the experience's own intent and what starts it — and
     * records the person's reasons with {@code edrak.record_decision} about the experience, in their words. Once a
     * decision about it is recorded the move is gone; confirmed, that decision is what the critic's check reads. The
     * newest experience first; it steps aside once shown, as every move does. SES-00001239 and SES-00001240 were each
     * handed a CONSTITUTION_CONCERN instead, which Nawaar could neither revise nor escalate.
     */
    private NextMove explainReasoning(AgentSession session, Pass pass) {
        var source = unexplained == null ? null : unexplained.getIfAvailable();
        if (source == null) {
            return null;
        }
        List<UnexplainedExperiences.Unexplained> open;
        try {
            open = source.of(session.getPublicId(), List.of());
        } catch (RuntimeException unread) {
            log.debug("{}: the experiences to explain were not read for the next move: {}", session.getPublicId(),
                    unread.getMessage());
            return null;
        }
        for (var e : open) {
            if (pass.aside().contains(EXPLAIN_REASONING + "|" + e.publicId())) {
                continue;
            }
            var args = new LinkedHashMap<String, Object>();
            args.put("sessionId", session.getPublicId());
            args.put("experience", e.code());
            if (!e.domainCodes().isEmpty()) {
                args.put("domainCodes", e.domainCodes());
            }
            return HandBack.of(EXPLAIN_REASONING, explainWhy(e), List.of(e.publicId()), List.of(),
                    "edrak.record_decision", args, Map.of(
                            "decision", "what the person says the experience does, as they put it",
                            "rationale", "why it should work this way, as the person gave it — what it avoids, what it "
                                    + "protects, what was tried before",
                            "context", "the situation the person describes that made this the way, from their words",
                            "sourceQuotes", "the person's own words giving the reasons, verbatim from their turns"));
        }
        return null;
    }

    /** The question, made concrete by the experience's own words: its name, its intent and what starts it. */
    static String explainWhy(UnexplainedExperiences.Unexplained e) {
        var why = new StringBuilder(e.publicId()).append(' ').append(quoted(clip(e.name(), 120)))
                .append(" v").append(e.version()).append(" was proposed in this conversation, and no decision says why "
                        + "it should work this way. An experience whose reasoning was never written down cannot be "
                        + "explained to the person it affects, and the step whose purpose nobody recorded is the one "
                        + "that gets removed. Ask the person why");
        if (e.intent() != null && !e.intent().isBlank()) {
            why.append(" it should be ").append(quoted(clip(e.intent(), 200)));
        }
        if (e.trigger() != null && !e.trigger().isBlank()) {
            why.append(", starting from ").append(quoted(clip(e.trigger(), 160)));
        }
        why.append(", rather than another way — what it avoids, what it protects, what they tried before. Record "
                + "their reasons with edrak.record_decision about ").append(e.code()).append(", in their words, with "
                + "the words that gave them as sourceQuotes. Never supply the reasons yourself.");
        return why.toString();
    }

    /**
     * 2d'. STRENGTHEN_PAIN (the owner, 9 November 2026; ADR-103 amendment 1): Helix's weighing, real and core, confirms
     * a pain Labeeb or Nawaar brought. When Helix weighed a pain of this conversation and did not judge it both real
     * and core, the pain stays proposed and nothing is manufactured on it: tell the person, as Helix's view, what it
     * judged, and ask them to say more — what happens, to whom, how often, what it costs — or to reword it in their
     * words ({@code edrak.revise_pain}), which is weighed again. Never a contest, never Helix's words as theirs. Only a
     * pain with no confirmed version (a person's confirmation stands whatever Helix says), and only while the ruling is
     * on.
     */
    private NextMove strengthenPain(AgentSession session, Pass pass, List<PainHere> pains,
                                    Map<String, PainHelixWeights.Helix> weighed) {
        var confirms = helixConfirms == null ? null : helixConfirms.getIfAvailable();
        if (confirms == null || !confirms.enabled() || weighed.isEmpty()) {
            return null;
        }
        var doubted = pains.stream().filter(p -> {
            var h = weighed.get(p.ref());
            return h != null && (h.real() != null || h.core() != null)
                    && !(Boolean.TRUE.equals(h.real()) && Boolean.TRUE.equals(h.core()))
                    && !pass.aside().contains(STRENGTHEN_PAIN + "|" + p.ref());
        }).toList();
        if (doubted.isEmpty()) {
            return null;
        }
        List<String> proposed;
        try {
            proposed = jdbc.queryForList("select p.public_id from pain p where p.public_id = any(?) "
                            + "and p.archived_at is null and p.merged_into is null and not exists (select 1 from "
                            + "pain_version v where v.pain_id = p.id and v.state = 'CONFIRMED')", String.class,
                    (Object) doubted.stream().map(PainHere::ref).toArray(String[]::new));
        } catch (RuntimeException unread) {
            log.debug("{}: which pains stay proposed was not read: {}", session.getPublicId(), unread.getMessage());
            return null;
        }
        for (var pain : doubted) {
            if (!proposed.contains(pain.ref())) {
                continue;
            }
            var helix = weighed.get(pain.ref());
            var judged = new ArrayList<String>();
            if (helix.real() != null) {
                judged.add(helix.real() ? "real" : "not real");
            }
            if (helix.core() != null) {
                judged.add(helix.core() ? "core" : "not core (perhaps a symptom of another pain)");
            }
            var refs = new ArrayList<String>();
            refs.add(pain.ref());
            if (helix.enrichmentRef() != null) {
                refs.add(helix.enrichmentRef());
            }
            var why = "Helix, an outside agent, weighed the person's pain " + pain.ref() + " "
                    + quoted(clip(pain.statement(), QUOTE_SAID)) + " ("
                    + (helix.enrichmentRef() == null ? "its weighing" : helix.enrichmentRef()) + ") and judged it "
                    + String.join(", ", judged) + ". A pain Labeeb or Nawaar brings is confirmed when Helix judges it "
                    + "both real and core (the owner's ruling, 9 November 2026); until then " + pain.ref()
                    + " stays proposed and nothing is manufactured on it. Tell the person, as Helix's view at 0.5 — not "
                    + "ISC's knowledge — and ask them to say more: what happens, to whom, how often, what it costs "
                    + "them, what they tried. Record what they add in their words with edrak.revise_pain (a sharper "
                    + "wording); the new wording is weighed again. Never rewrite " + pain.ref() + " in Helix's words "
                    + "or tell them their pain is not real.";
            return new NextMove(STRENGTHEN_PAIN, why, refs, List.of(), null, null);
        }
        return null;
    }

    /**
     * 2d''. CONFIRM_PERSONA (the owner, 9 November 2026; ADR-103 amendment 1a: "let Helix suggest the persona, to be
     * confirmed by Labeeb, Nawaar, or the EdrakQi console"). A pain this conversation brought, its newest version still
     * PROPOSED, names an audience with no confirmed definition, and the audience's newest version is Helix's suggestion
     * (PROPOSED, EXTERNAL_AGENT): tell the person how Helix describes that audience — its name and description, quoted
     * as Helix's at 0.5 — and, if they agree, confirm it with {@code edrak.confirm_persona}; where they disagree,
     * propose their definition with {@code edrak.propose_persona}. Confirming it releases the pain Helix weighed real and
     * core. Only in Labeeb's or Nawaar's conversation, while {@code edrak.persona.helix-suggests.agents-confirm} is on;
     * one audience at a time, the core pain's first. A new suggestion for the same audience is a new object.
     */
    private NextMove confirmPersona(AgentSession session, Pass pass, List<PainHere> pains) {
        var service = personas == null ? null : personas.getIfAvailable();
        if (service == null || !service.agentsConfirmHelix() || pains.isEmpty()
                || !com.isc.edrak.persona.PersonaService.CONFIRMING_AGENTS.contains(session.getAgentClass())) {
            return null;
        }
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("""
                            select p.public_id as pain, ps.public_id as persona, ps.code as code, pv.version as version,
                                   pv.name as name, pv.description as description, pv.origin_ref as enrichment,
                                   pv.suggested_changes::text as changes
                            from pain p
                            join pain_version v on v.pain_id = p.id
                             and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                            cross join lateral unnest(v.persona_codes) as c(code)
                            join persona ps on ps.code = c.code
                            join persona_version pv on pv.persona_id = ps.id
                             and pv.version = (select max(y.version) from persona_version y where y.persona_id = ps.id)
                            where p.public_id = any(?) and p.archived_at is null and p.merged_into is null
                              and v.state = 'PROPOSED' and pv.state = 'PROPOSED' and pv.origin = 'EXTERNAL_AGENT'
                              and not exists (select 1 from persona_version z where z.persona_id = ps.id
                                              and z.state = 'CONFIRMED')
                            order by ps.code""",
                    (Object) pains.stream().map(PainHere::ref).toArray(String[]::new));
        } catch (RuntimeException unread) {
            log.debug("{}: the personas Helix suggested were not read: {}", session.getPublicId(), unread.getMessage());
            return null;
        }
        for (var pain : pains) {
            for (var row : rows) {
                if (!pain.ref().equals(row.get("pain"))) {
                    continue;
                }
                var personaRef = String.valueOf(row.get("persona"));
                var version = ((Number) row.get("version")).longValue();
                var enr = row.get("enrichment") == null ? null : String.valueOf(row.get("enrichment"));
                var mark = personaRef + " v" + version;
                if (pass.aside().contains(CONFIRM_PERSONA + "|" + pain.ref() + "@" + mark)) {
                    continue;
                }
                var refs = new ArrayList<String>();
                refs.add(pain.ref());
                refs.add(personaRef);
                if (enr != null) {
                    refs.add(enr);
                }
                var why = "The person's pain " + pain.ref() + " " + quoted(clip(pain.statement(), QUOTE_SAID))
                        + " names the audience " + row.get("code") + " (" + personaRef + "), and nobody has confirmed "
                        + "who that is, so the pain cannot be confirmed until it is, even on Helix's weighing. Helix, an "
                        + "outside agent, suggested a definition (" + (enr == null ? "its suggestion" : enr)
                        + ", version " + version + "): it calls them "
                        + quoted(clip(String.valueOf(row.get("name")), QUOTE_SAID)) + " and describes them as "
                        + quoted(clip(String.valueOf(row.get("description")), 400)) + ". "
                        + personaChanges(row.get("changes")) + "Tell the person how Helix "
                        + "describes this audience, as Helix's view at 0.5 — not ISC's knowledge — and what it "
                        + "changed of what they said, and ask whether it is right. If they agree, confirm it with edrak.confirm_persona {personaRef " + personaRef
                        + ", version " + version + "}, with what they said as the reason; confirming it confirms the "
                        + "pains it held back. Where they disagree or would put it better, do not confirm: propose their "
                        + "definition with edrak.propose_persona (code " + row.get("code") + "), in their words. Never "
                        + "confirm it without asking them.";
                var args = new java.util.LinkedHashMap<String, Object>();
                args.put("personaRef", personaRef);
                args.put("version", version);
                return HandBack.of(CONFIRM_PERSONA, why, refs, List.of(),
                        com.isc.edrak.mcp.McpToolService.TOOL_CONFIRM_PERSONA, args, null, mark, false);
            }
        }
        return null;
    }

    /**
     * What Helix changed of the definition the agents wrote down (ADR-103 amendment 2, P3: "the confirmer sees them"),
     * as one or two sentences for the conversation; empty for a suggestion that keeps none (before revision 3).
     */
    static String personaChanges(Object stored) {
        if (stored == null) {
            return "";
        }
        try {
            var node = new tools.jackson.databind.ObjectMapper().readTree(String.valueOf(stored));
            var sb = new StringBuilder();
            var kept = node.path("kept").size();
            var corrected = node.path("corrected");
            var dropped = node.path("dropped");
            var added = node.path("added");
            sb.append("Of the ").append(kept + corrected.size() + dropped.size())
              .append(" goals and constraints the agents wrote down, Helix kept ").append(kept);
            if (!corrected.isEmpty()) {
                sb.append("; it changed ");
                var i = 0;
                for (var c : corrected) {
                    sb.append(i++ == 0 ? "" : ", ").append(quoted(clip(c.path("was").asString(""), QUOTE_SAID)))
                      .append(c.path("now").isString() ? " to " + quoted(clip(c.path("now").asString(""), QUOTE_SAID))
                              : " (left out)");
                    if (c.path("why").isString()) {
                        sb.append(" because ").append(quoted(clip(c.path("why").asString(""), QUOTE_SAID)));
                    }
                }
            }
            if (!dropped.isEmpty()) {
                sb.append("; it left out, without saying why: ");
                var i = 0;
                for (var d : dropped) {
                    sb.append(i++ == 0 ? "" : ", ").append(quoted(clip(d.asString(""), QUOTE_SAID)));
                }
            }
            if (!added.isEmpty()) {
                sb.append("; it added ").append(added.size()).append(" of its own: ");
                var i = 0;
                for (var a : added) {
                    sb.append(i++ == 0 ? "" : ", ").append(quoted(clip(a.path("text").asString(""), QUOTE_SAID)));
                    if (a.path("basis").isString()) {
                        sb.append(" (").append(a.path("basis").asString("").toLowerCase(java.util.Locale.ROOT))
                          .append(')');
                    }
                }
            }
            return sb.append(". ").toString();
        } catch (RuntimeException unread) {
            return "";
        }
    }

    /**
     * 2e. RECOGNISE_SIMILAR_PAIN (1 November 2026): Helix weighed a pain this conversation brought and named pains like
     * it met elsewhere. Ask the person whether one of them says theirs better, or adds something to it — Helix's
     * words, said as Helix's, at 0.5. The person's own words stay the pain's record: nothing is rewritten, and what
     * they add is proposed in their words. One pain at a time, the core pain first; it steps aside once shown, as
     * every move does. SES-00001238: the weighing reached the conversation, and nothing asked the person about it.
     */
    private NextMove recogniseSimilarPain(Pass pass, List<PainHere> pains, Map<String, PainHelixWeights.Helix> weighed) {
        for (var pain : pains) {
            var helix = weighed.get(pain.ref());
            if (helix == null || helix.similarPains().isEmpty()
                    || pass.aside().contains(RECOGNISE_SIMILAR_PAIN + "|" + pain.ref())) {
                continue;
            }
            var refs = new ArrayList<String>();
            refs.add(pain.ref());
            if (helix.enrichmentRef() != null) {
                refs.add(helix.enrichmentRef());
            }
            var judged = new ArrayList<String>();
            if (Boolean.TRUE.equals(helix.reportedWorldwide())) {
                judged.add("pains like it are reported elsewhere");
            }
            if (helix.importance() != null) {
                judged.add("importance " + helix.importance());
            }
            if (helix.core() != null) {
                judged.add(helix.core() ? "core" : "not core");
            }
            var seen = helix.seenIn().stream()
                    .map(p -> String.join(", ", java.util.stream.Stream.of(p.organisation(), p.country())
                            .filter(x -> x != null && !x.isBlank()).toList()))
                    .filter(x -> !x.isBlank()).toList();
            return new NextMove(RECOGNISE_SIMILAR_PAIN, "Helix, an outside agent, weighed the person's pain "
                    + pain.ref() + " " + quoted(clip(pain.statement(), QUOTE_SAID)) + " ("
                    + (helix.enrichmentRef() == null ? "its weighing" : helix.enrichmentRef()) + ")"
                    + (judged.isEmpty() ? "" : ": " + String.join("; ", judged))
                    + (seen.isEmpty() ? "" : "; seen at " + String.join("; ", seen))
                    + ". It names pains like it met elsewhere: "
                    + String.join("; ", helix.similarPains().stream().map(x -> quoted(clip(x, 160))).toList())
                    + ". That is its view at 0.5 — not the person's words, not ISC's knowledge. Tell the person, as "
                    + "Helix's view, and ask whether one of these says their pain better or adds to it. Their own words "
                    + "stay the pain's record: never rewrite " + pain.ref() + " or put Helix's sentence in their mouth; "
                    + "anything new they say is proposed in their words.", refs, List.of(), null, null);
        }
        return null;
    }

    /**
     * 2e'. RESOLVED_ELSEWHERE (owner, 6 November 2026: "EdrakQi ... should make use of the return from helix to drive
     * next turn in the conversation with the expert or even labeeb and ask them if they want to confirm that current
     * pain in a broken experience is already identified and resolved elsewhere around the world"). Helix weighed a pain
     * this conversation brought, judged it core and named experiences built around the world to remove it. Ask the
     * person — the expert in Nawaar's conversation, the customer in Labeeb's — whether theirs is the pain identified
     * and resolved there, naming what was built and the pains like it Helix met; if it is, ask what of that resolution
     * they would want here and propose it against the pain in their words ({@code edrak.propose_solution}, citing
     * nothing of Helix's as theirs); if it is not, record that they did not recognise it
     * ({@code edrak.suggestion_outcome} DECLINED on the SUG- of what was built). All of it is Helix's view at 0.5: never
     * ISC's knowledge, never the pain's confirmation — only a person with authority confirms a pain.
     *
     * <p>Not while {@code PROPOSE_EXPERIENCE} already offers the same pain's built experiences (no experience placed for
     * it and none in play): that move asks the same question as it asks for the experience. So this is the question
     * for a pain met in an experience that already exists — the broken experience — or one the agenda has moved past.
     * The core pain first; a pain a solution from this conversation already answers is not asked about.
     */
    private NextMove resolvedElsewhere(AgentSession session, Pass pass, List<PainHere> pains,
                                       Map<String, PainHelixWeights.Helix> whole,
                                       Map<String, PainHelixWeights.Helix> weighed, List<NextMove> before) {
        for (var pain : pains) {
            var helix = whole.get(pain.ref());
            if (pain.solved() || !offersBuilt(helix)
                    || pass.aside().contains(RESOLVED_ELSEWHERE + "|" + pain.ref())) {
                continue;
            }
            var offeredAlready = offersBuilt(weighed.get(pain.ref())) && before.stream()
                    .anyMatch(m -> PROPOSE_EXPERIENCE.equals(m.kind()) && m.refs().contains(pain.ref()));
            if (offeredAlready) {
                continue;
            }
            return resolvedElsewhereMove(session, pain.experienceRef() != null ? pain
                    : new PainHere(pain.ref(), pain.statement(), pain.area(), metIn(pain.ref()), pain.solved(),
                    pain.at()), helix);
        }
        return null;
    }

    /** The experience a pain is placed in (a live edge), the newest; null when none or it cannot be read. */
    private String metIn(String painRef) {
        try {
            return jdbc.query("""
                    select e.public_id from pain_relationship r join pain p on p.id = r.pain_id
                    join experience e on e.id = r.experience_id
                    where p.public_id = ? and r.state in ('PROPOSED', 'CONFIRMED')
                    order by r.state = 'CONFIRMED' desc, r.proposed_at desc limit 1""",
                    rs -> rs.next() ? rs.getString(1) : null, painRef);
        } catch (RuntimeException unread) {
            return null;
        }
    }

    /** The RESOLVED_ELSEWHERE move for one pain and Helix's weighing of it. */
    static NextMove resolvedElsewhereMove(AgentSession session, PainHere pain, PainHelixWeights.Helix helix) {
        var built = helix.builtExperiences().stream().limit(BUILT_NAMED).toList();
        var refs = new ArrayList<String>();
        refs.add(pain.ref());
        if (pain.experienceRef() != null) {
            refs.add(pain.experienceRef());
        }
        if (helix.enrichmentRef() != null) {
            refs.add(helix.enrichmentRef());
        }
        built.stream().map(PainHelixWeights.Built::ref).filter(r -> r != null && !refs.contains(r)).forEach(refs::add);
        var seen = helix.seenIn().stream()
                .map(p -> String.join(", ", java.util.stream.Stream.of(p.organisation(), p.country())
                        .filter(x -> x != null && !x.isBlank()).toList()))
                .filter(x -> !x.isBlank()).limit(BUILT_NAMED).toList();
        var similar = helix.similarPains().stream().limit(SIMILAR_NAMED).map(x -> quoted(clip(x, 160))).toList();
        var why = new StringBuilder("Helix, an outside agent, weighed the person's pain ").append(pain.ref())
                .append(' ').append(quoted(clip(pain.statement(), QUOTE_SAID))).append(" (")
                .append(helix.enrichmentRef() == null ? "its weighing" : helix.enrichmentRef())
                .append(") as core");
        if (Boolean.TRUE.equals(helix.reportedWorldwide())) {
            why.append(", reported elsewhere");
        }
        if (!seen.isEmpty()) {
            why.append(" (seen at ").append(String.join("; ", seen)).append(')');
        }
        why.append(pain.experienceRef() == null ? "" : ", and the person meets it in " + pain.experienceRef())
                .append(". It names experiences built around the world that resolve such a pain: ")
                .append(String.join("; ", built.stream().map(SyncNextMove::builtLine).toList()));
        if (!similar.isEmpty()) {
            why.append("; and pains like it met elsewhere: ").append(String.join("; ", similar));
        }
        why.append(". That is its view at 0.5 — not the person's words, not ISC's knowledge. Tell the person, as Helix's view, and ask them to confirm whether the pain they meet")
                .append(pain.experienceRef() == null ? "" : " in " + pain.experienceRef())
                .append(" is the pain identified and resolved there. If it is, ask what of that resolution they would "
                        + "want here, and propose it with edrak.propose_solution against ").append(pain.ref())
                .append(" in their words (REMEDY or EXTENSION of the experience they meet it in, NEW_EXPERIENCE when it "
                        + "is something new). If it is not — another pain, or not core to them — record it with "
                        + "edrak.suggestion_outcome DECLINED on the SUG- of what was built, and propose what differs in "
                        + "their words. Never rewrite ").append(pain.ref())
                .append(" or put Helix's sentences in their mouth.");
        var args = new LinkedHashMap<String, Object>();
        args.put("sessionId", session.getPublicId());
        args.put("painRef", pain.ref());
        if (pain.experienceRef() != null) {
            args.put("experienceRef", pain.experienceRef());
        }
        return HandBack.of(RESOLVED_ELSEWHERE, why.toString(), refs, List.of(), "edrak.propose_solution", args, Map.of(
                "kind", "REMEDY or EXTENSION of the experience they meet it in, NEW_EXPERIENCE when it is new — as "
                        + "the person describes it",
                "quotes", "the person's own words confirming it and saying what they would want, verbatim from their "
                        + "turns",
                "howItRemovesThePain", "how the person says it removes " + pain.ref() + ", from their words"));
    }

    /** How many of the records memory holds against a challenge an INVESTIGATE move names. */
    static final int CONTRADICTING_NAMED = 3;

    /**
     * 2f. INVESTIGATE (ADR-100 part A), in a business agent's conversation: Helix offered an alternative explanation
     * of, an evidence-backed challenge to, or an experiment on a pain this conversation brought or observed, and
     * EdrakQi checked it against its memory ({@code CHA-}). The agent puts the question to the expert — Helix's words,
     * said as Helix's, at 0.5 — with what would change the hypothesis, and records the expert's answer with
     * {@code edrak.suggestion_outcome} on the SUG-: AFFIRMED when they recognise it (what they say of the pain is then
     * proposed in their words), DECLINED with their reason when it does not hold (the pain is reaffirmed as stated).
     * Challenges first. Only what the conversation's clearance reaches: the suggestion, and the records memory holds
     * against it, are left out above it; the records are named by reference, never by their text. Its refs lead with
     * the SUG- (what the move is known by, and retires on), then the pain, the CHA-, the ENR- and the contradicting
     * records, so {@code causedBy} names the suggestion and the check.
     */
    private NextMove investigate(AgentSession session, Pass pass, List<PainHere> pains) {
        var source = challenges == null ? null : challenges.getIfAvailable();
        if (source == null || session.getAgentClass() != AgentClass.BUSINESS_AGENT || pains.isEmpty()) {
            return null;
        }
        List<com.isc.edrak.challenge.ChallengeAssessments.Open> open;
        try {
            open = source.openFor(session.getPublicId(), pains.stream().map(PainHere::ref).toList(),
                    session.getClearance() == null ? Classification.INTERNAL : session.getClearance());
        } catch (RuntimeException unread) {
            log.debug("{}: Helix's checked challenges were not read for the next move: {}", session.getPublicId(),
                    unread.getMessage());
            return null;
        }
        // ADR-103 part A (audit A-7, B-7): repetition is controlled per pain across conversations. A suggestion the
        // expert already answered about this pain in any conversation (a revision, refinement or reaffirmation naming
        // it, an AFFIRMED or DECLINED outcome, an answer recorded on its move) is not asked again; a NOT_HEARD outcome
        // or "needs more investigation" is no answer and closes nothing. A question answered by a new uncertainty or a
        // new facet is not asked again either; the suggestion's other questions may be.
        var answered = answeredAnywhere(session, open);
        if (!answered.suggestions().isEmpty() || !answered.questionKeys().isEmpty()) {
            open = open.stream().filter(o -> !answered.suggestions().contains(o.assessment().suggestionRef())).toList();
        }
        // ADR-102 part C: where the pain's hypotheses are weighed, the question that best separates them.
        var steered = steered(session, pass, pains, open, answered.questionKeys());
        if (steered != null) {
            return steered.orElse(null);
        }
        for (var o : open) {
            if (pass.aside().contains(INVESTIGATE + "|" + o.assessment().suggestionRef())
                    || answered.questionKeys().contains(openKey(o.assessment().suggestionRef()))) {
                continue;
            }
            return investigateMove(o, pains);
        }
        return null;
    }

    /** The key of a suggestion's own question, nothing on file sought ({@code SUG-…|OPEN|}). */
    static String openKey(String suggestionRef) {
        return com.isc.edrak.hypothesis.HypothesisWeighing.key(suggestionRef,
                com.isc.edrak.hypothesis.HypothesisWeighing.Focus.OPEN, null);
    }

    /** The INVESTIGATE move that puts one checked suggestion to the expert (ADR-100 part A). */
    private NextMove investigateMove(com.isc.edrak.challenge.ChallengeAssessments.Open o, List<PainHere> pains) {
        var a = o.assessment();
        var pain = pains.stream().filter(p -> p.ref().equals(a.painRef())).findFirst().orElse(null);
        var against = a.contradictingRefs().stream().limit(CONTRADICTING_NAMED).toList();
        var refs = new ArrayList<String>();
        refs.add(a.suggestionRef());
        refs.add(a.painRef());
        refs.add(a.ref());
        if (a.enrichmentRef() != null) {
            refs.add(a.enrichmentRef());
        }
        refs.addAll(against);
        var question = investigateQuestion(a.suggestionKind(), o.text(), o.because());
        var change = "If the expert recognises it from their own cases, call edrak.revise_pain on " + a.painRef()
                + " (REVISION if the claim changes, REFINEMENT if it is sharpened) in their words, causedBy "
                + a.suggestionRef() + " and " + a.ref() + ": " + a.painRef() + " is revised only by their words. "
                + "If they say why it does not hold, call edrak.reaffirm_pain on " + a.painRef()
                + " with their words and evidence, causedBy " + a.suggestionRef() + " and " + a.ref()
                + ". Either answers this move. Record the outcome on " + a.suggestionRef()
                + " only after that call, never instead of it.";
        var memory = new StringBuilder();
        // ADR-102 part B: what stands against the pain is validated; the rule's are open recorded contradictions,
        // the rest a person with authority over the area validated.
        var byRule = new java.util.HashSet<String>();
        a.evidence().stances().stream()
                .filter(s -> s.basis() == com.isc.edrak.challenge.EvidenceStance.Basis.RULE
                        && s.stance() == com.isc.edrak.challenge.EvidenceStance.Stance.CONTRADICTING
                        && s.towardRef().equals(a.painHypothesis()))
                .forEach(s -> byRule.add(s.itemRef()));
        var ruled = against.stream().filter(byRule::contains).toList();
        var validatedAgainst = against.stream().filter(r -> !byRule.contains(r)).toList();
        if (!ruled.isEmpty()) {
            memory.append(" EdrakQi's memory check ").append(a.ref()).append(" found confirmed records in an open "
                    + "recorded contradiction on this ground: ").append(String.join(", ", ruled))
                    .append(" — ask the expert which holds.");
        }
        if (!validatedAgainst.isEmpty()) {
            memory.append(" On EdrakQi's memory check ").append(a.ref()).append(", a person with authority over "
                    + "the area validated that ").append(String.join(", ", validatedAgainst))
                    .append(validatedAgainst.size() == 1 ? " contradicts" : " contradict")
                    .append(" the pain as stated — ask the expert what they make of it.");
        }
        // WP-E (ADR-103 part E): a record recall found in an open recorded contradiction elsewhere is disputed ground —
        // an INCONCLUSIVE stance with provenance.disputedGround and the REL- — never a plain related record.
        var disputed = new ArrayList<String>();
        for (var st : a.evidence().stances()) {
            if (st.stance() == com.isc.edrak.challenge.EvidenceStance.Stance.INCONCLUSIVE && st.provenance() != null
                    && Boolean.TRUE.equals(asBoolean(st.provenance().get("disputedGround")))) {
                var rels = relRefs(st.provenance());
                var said = st.itemRef() + " (disputed elsewhere" + (rels.isEmpty() ? "" : " (" + String.join(", ", rels)
                        + ")") + ")";
                if (!disputed.contains(said)) {
                    disputed.add(said);
                }
            }
        }
        if (!disputed.isEmpty()) {
            memory.append(" Records memory holds on related ground are disputed elsewhere, not evidence against the "
                    + "pain: ").append(String.join(", ", disputed.stream().limit(CONTRADICTING_NAMED).toList()))
                    .append('.');
        }
        if (against.isEmpty()) {
            memory.append(" EdrakQi's memory check ").append(a.ref()).append(" found ")
                    .append(a.related().isEmpty() ? "nothing confirmed on this ground"
                            : Math.max(0, a.related().size() - disputed.size()) + " related confirmed record(s)"
                            + (disputed.isEmpty() ? "" : ", " + disputed.size() + " disputed elsewhere")
                            + " and nothing against it")
                    .append('.');
        }
        var supported = a.evidence().validatedRefs(a.painHypothesis(),
                com.isc.edrak.challenge.EvidenceStance.Stance.SUPPORTING);
        if (!supported.isEmpty()) {
            memory.append(" A person with authority over the area validated that ")
                    .append(String.join(", ", supported.stream().limit(CONTRADICTING_NAMED).toList()))
                    .append(" support").append(supported.size() == 1 ? "s" : "").append(" the pain as stated.");
        }
        if (!a.facetsTouched().isEmpty()) {
            memory.append(" It touches ").append(String.join(", ", a.facetsTouched().stream()
                    .map(f -> f.get("code") + " (" + f.get("status") + ")").toList()))
                    .append(a.experienceRef() == null ? "" : " of " + a.experienceRef()).append('.');
        }
        // ADR-102 part B: a model's reading no person has validated is something to ask about, never established.
        var askAbout = a.advisoryOnPain().stream()
                .filter(s -> s.stance() != com.isc.edrak.challenge.EvidenceStance.Stance.INCONCLUSIVE)
                .limit(CONTRADICTING_NAMED).toList();
        if (!askAbout.isEmpty()) {
            memory.append(" A model's advisory reading, not established and not ISC's knowledge: ")
                    .append(String.join(", ", askAbout.stream().map(s -> s.itemRef() + " may "
                            + (s.stance() == com.isc.edrak.challenge.EvidenceStance.Stance.SUPPORTING
                            ? "support" : "contradict") + " it").toList()))
                    .append(" — ask the expert about them; never present them as found.");
        }
        var args = new LinkedHashMap<String, Object>();
        args.put("suggestionRef", a.suggestionRef());
        args.put("assessmentRef", a.ref());
        args.put("challengeKind", a.suggestionKind());
        args.put("question", question);
        // ADR-103 part A: the question is known by its key and focus; edrak.record_answer links an answer to them.
        args.put("questionKey", openKey(a.suggestionRef()));
        args.put("focus", Map.of("focus", "OPEN", "about", a.suggestionRef(), "pain", a.painRef()));
        args.put("whatWouldChange", change + " Any other answer — a new uncertainty, a facet they raise, or that they "
                + "need to look into it — is recorded with edrak.record_answer on this move (NEW_UNCERTAINTY, "
                + "NEW_FACET, NEEDS_MORE_INVESTIGATION); never leave it unrecorded.");
        if (!askAbout.isEmpty()) {
            args.put("askAbout", askAbout.stream().map(s -> Map.of("ref", s.itemRef(), "stance",
                    s.stance().name(), "basis", s.basis().name(), "validation", s.validation().name(),
                    "stanceRef", s.ref())).toList());
        }
        var why = "Helix, an outside agent, weighed the expert's pain " + a.painRef()
                + (pain == null || pain.statement() == null ? "" : " " + quoted(clip(pain.statement(), QUOTE_SAID)))
                + " and offers " + investigateKind(a.suggestionKind()) + ": " + quoted(clip(o.text(), 240))
                + (o.because() == null ? "" : " (" + quoted(clip(o.because(), 200)) + ")")
                + " (" + a.suggestionRef() + (o.sources() > 0 ? ", " + o.sources() + " source(s)" : "") + ")."
                + memory + " That is its view at 0.5 — not the expert's words, not ISC's knowledge. Ask the "
                + "expert: " + quoted(question) + " " + change;
        return new NextMove(INVESTIGATE, why, refs, List.of(), null, args, List.of(), a.suggestionKind());
    }

    // ── ADR-102 part C: investigation chooses between hypotheses ──────────

    /** The INVESTIGATE mark of a move that stops investigating a pain whose understanding is established. */
    public static final String ESTABLISHED = "ESTABLISHED";

    /** A focus that is a record's reference (KN-…, EVS-…), carried in the move's refs. */
    private static final java.util.regex.Pattern FOCUS_REF = java.util.regex.Pattern.compile("^[A-Z]{2,4}-\\d{8}$");

    /** What one steered pain weighed to in this pass. */
    private record Steered(PainHere pain, com.isc.edrak.hypothesis.PainHypotheses.Weighing weighing,
                           com.isc.edrak.hypothesis.HypothesisWeighing.WeighedHypotheses weighed) {
    }

    /**
     * ADR-102 part C: for each pain here under investigation whose area is steered, its competing hypotheses are
     * weighed (a snapshot kept when what they rest on changed) and the question whose answer would best separate the
     * leading ones is asked — not the next suggestion in line. A pain whose understanding is established is not asked
     * about; when nothing is left to ask, the move says investigation of it stops, and why. Null when no pain here is
     * steered (or the weighing could not be read): the move in line, as before.
     */
    private java.util.Optional<NextMove> steered(AgentSession session, Pass pass, List<PainHere> pains,
                                                 List<com.isc.edrak.challenge.ChallengeAssessments.Open> open,
                                                 java.util.Set<String> answeredKeys) {
        var source = hypotheses == null ? null : hypotheses.getIfAvailable();
        if (source == null) {
            return null;
        }
        var steeredPains = pains.stream().filter(p -> source.steers(p.area())).toList();
        if (steeredPains.isEmpty()) {
            return null;
        }
        var ceiling = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        var openHere = new LinkedHashMap<String, com.isc.edrak.challenge.ChallengeAssessments.Open>();
        for (var o : open) {
            if (!pass.aside().contains(INVESTIGATE + "|" + o.assessment().suggestionRef())) {
                openHere.putIfAbsent(o.assessment().suggestionRef(), o);
            }
        }
        // Only a steered pain with something open here is weighed: nothing open, nothing to ask or to stop asking.
        var painOf = new LinkedHashMap<String, PainHere>();
        pains.forEach(p -> painOf.putIfAbsent(p.ref(), p));
        var toWeigh = steeredPains.stream().filter(p -> openHere.values().stream()
                .anyMatch(o -> p.ref().equals(o.assessment().painRef()))).toList();
        if (toWeigh.isEmpty()) {
            return null;
        }
        var weighings = new LinkedHashMap<String, com.isc.edrak.hypothesis.PainHypotheses.Weighing>();
        var weighed = new LinkedHashMap<String, Steered>();
        try {
            for (var p : toWeigh) {
                source.reweigh(p.ref(), session.getPublicId(), ceiling).filter(w -> w.snapshot() != null)
                        .ifPresent(w -> weighings.put(p.ref(), w));
            }
            var asked = weighings.isEmpty() ? Map.<String, Integer>of() : source.asked(session.getPublicId(),
                    weighings.values().stream().map(w -> w.snapshot().ref()).toList());
            for (var e : weighings.entrySet()) {
                var p = painOf.get(e.getKey());
                weighed.put(p.ref(), new Steered(p, e.getValue(), source.weigh(e.getValue().held(),
                        ref -> openHere.containsKey(ref)
                                && p.ref().equals(openHere.get(ref).assessment().painRef()), asked)));
            }
        } catch (RuntimeException unread) {
            log.debug("{}: the pain's hypotheses were not weighed for the next move: {}", session.getPublicId(),
                    unread.getMessage());
            return null;
        }
        // The best question of every weighed pain: the highest score, the pain listed first on a tie. ADR-103 part A
        // (audit A-9): a question retired here, or answered in any conversation, is skipped for the next best.
        Steered best = null;
        com.isc.edrak.hypothesis.HypothesisWeighing.DiscriminatingQuestion bestQ = null;
        for (var x : weighed.values()) {
            var q = askable(x.weighed(), pass, answeredKeys);
            if (q != null && (bestQ == null || q.score() > bestQ.score())) {
                best = x;
                bestQ = q;
            }
        }
        var settled = weighed.values().stream()
                .filter(x -> x.weighed().understanding()
                        == com.isc.edrak.hypothesis.HypothesisWeighing.Understanding.ESTABLISHED)
                .toList();
        // In the order the move offered them before part C: a suggestion of a pain that is not steered, or that could
        // not be weighed, is asked as before when its turn comes; the first one of a weighed pain stands for the best
        // question of all weighed pains.
        for (var o : openHere.values()) {
            if (!weighed.containsKey(o.assessment().painRef())) {
                return java.util.Optional.of(investigateMove(o, pains));
            }
            if (best != null) {
                var q = bestQ;
                return java.util.Optional.of(withRationale(investigateMove(openHere.get(q.about()), pains), best, q,
                        settled));
            }
        }
        // No question left anywhere in the conversation: a pain whose understanding is established says so.
        for (var x : settled) {
            if (!pass.aside().contains(INVESTIGATE + "|" + x.weighing().snapshot().ref())) {
                return java.util.Optional.of(understandingEstablished(x));
            }
        }
        return java.util.Optional.empty();
    }

    /**
     * The best question of a weighed set still to ask: none once understanding is established; else the first, best
     * first, not retired in this conversation ({@code INVESTIGATE|<key>}) and not answered in any.
     */
    private static com.isc.edrak.hypothesis.HypothesisWeighing.DiscriminatingQuestion askable(
            com.isc.edrak.hypothesis.HypothesisWeighing.WeighedHypotheses w, Pass pass, java.util.Set<String> answered) {
        if (w.chosen().isEmpty()) {
            return null;
        }
        for (var q : w.questions()) {
            if (!pass.aside().contains(INVESTIGATE + "|" + q.key()) && !answered.contains(q.key())) {
                return q;
            }
        }
        return null;
    }

    /**
     * ADR-103 part A (audit A-11): the question put to the expert, built from the focus the weighing chose — the facet
     * the record lacks, the record in dispute, the model's reading to test — with Helix's own question after it as
     * context. Records are named by reference, never by their text.
     */
    static String focusQuestion(com.isc.edrak.hypothesis.HypothesisWeighing.DiscriminatingQuestion q, String helix) {
        var focused = switch (q.focus()) {
            case MISSING_EVIDENCE -> "The record lacks " + q.evidence() + ", and that is what would tell your pain "
                    + "apart from the outside view " + q.about() + ": in your own cases, what does " + q.evidence()
                    + " look like?";
            case CONTESTED -> "EdrakQi's memory holds " + q.evidence() + " in an open recorded contradiction on this "
                    + "ground: in your experience, which holds — the pain as you stated it, or what " + q.evidence()
                    + " records?";
            case ADVISORY -> "A model read " + q.evidence() + " as bearing on " + q.toward() + " (" + q.stanceRef()
                    + ", not validated by anyone): does what " + q.evidence() + " records match your own cases?";
            case OPEN -> null;
        };
        return focused == null ? helix : focused + " (The outside view it tests: " + helix + ")";
    }

    /** The move in line, with the snapshot it was chosen from and why this question over the others. */
    private static NextMove withRationale(NextMove base, Steered s,
                                          com.isc.edrak.hypothesis.HypothesisWeighing.DiscriminatingQuestion q,
                                          List<Steered> settled) {
        var w = s.weighed();
        var snapshot = s.weighing().snapshot().ref();
        var runner = w.runnerUp().orElse(null);
        var rationale = new LinkedHashMap<String, Object>();
        rationale.put("snapshot", snapshot);
        rationale.put("pain", w.pain());
        rationale.put("understanding", w.understanding().name());
        rationale.put("hypotheses", standings(w));
        rationale.put("leading", w.leading());
        rationale.put("margin", w.margin());
        rationale.put("closeness", w.closeness());
        rationale.put("question", question(q));
        rationale.put("runnerUp", runner == null ? null : question(runner));
        rationale.put("considered", w.questions().size());
        rationale.put("answers", q.answers().stream().map(a -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("answer", a.answer());
            m.put("favours", a.favours());
            m.put("then", a.then());
            return m;
        }).toList());
        // ADR-103 E: why the set is not established, and what each hypothesis rests on.
        rationale.put("notEstablished", w.notEstablished());
        rationale.put("settled", settled.stream().map(x -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("pain", x.pain().ref());
            m.put("snapshot", x.weighing().snapshot().ref());
            m.put("established", x.weighed().established());
            return m;
        }).toList());
        var args = new LinkedHashMap<String, Object>(base.args() == null ? Map.of() : base.args());
        args.put("rationale", rationale);
        // ADR-103 part A (audit A-11): the move carries the focus it was chosen for, in its question, its args and
        // its refs, so the answer recorded on it says which evidence it was about.
        var helix = String.valueOf(args.get("question"));
        args.put("helixQuestion", helix);
        args.put("question", focusQuestion(q, helix));
        args.put("questionKey", q.key());
        var focus = new LinkedHashMap<String, Object>();
        focus.put("focus", q.focus().name());
        focus.put("about", q.about());
        if (q.evidence() != null) {
            focus.put("evidence", q.evidence());
        }
        if (q.stanceRef() != null) {
            focus.put("stanceRef", q.stanceRef());
        }
        if (q.toward() != null) {
            focus.put("toward", q.toward());
        }
        args.put("focus", focus);
        var refs = new ArrayList<>(base.refs());
        refs.add(snapshot);
        if (q.evidence() != null && FOCUS_REF.matcher(q.evidence()).matches() && !refs.contains(q.evidence())) {
            refs.add(q.evidence());
        }
        if (q.stanceRef() != null && !refs.contains(q.stanceRef())) {
            refs.add(q.stanceRef());
        }
        var tooFew = "LEANING".equals(String.valueOf(w.understanding()))
                && com.isc.edrak.hypothesis.IndependentSupport.TOO_FEW_INDEPENDENT_VALIDATORS.equals(w.notEstablished());
        var why = (tooFew ? base.why() + " The evidence leans one way, but too few independent people validated it: "
                + "a second person with authority over the area and no stake in the pain is needed before it can be "
                + "established." : base.why()) + " Put it this way, on its focus: " + quoted(String.valueOf(args.get("question")))
                + " EdrakQi weighed the competing hypotheses (" + snapshot + "): "
                + String.join(", ", w.hypotheses().stream()
                .filter(com.isc.edrak.hypothesis.HypothesisWeighing.HypothesisStanding::live)
                .map(SyncNextMove::standingSaid).toList())
                + ". This question best separates the leading ones: it seeks " + sought(q) + " (score "
                + q.score() + (runner == null ? "" : "; next best " + runner.about() + "/" + runner.focus() + " "
                + runner.score()) + "). " + q.answers().stream().map(a -> "If "
                + a.answer().toLowerCase(Locale.ROOT) + ": " + a.then() + ".").reduce((a, b) -> a + " " + b)
                .orElse("");
        return new NextMove(INVESTIGATE, why, refs, base.quotes(), base.tool(), args, base.toFill(), base.mark());
    }

    /**
     * The move that stops investigating a pain: its understanding is established by validated evidence. It asks
     * nothing new of the expert; it says where the evidence points, and that a person confirms what follows.
     */
    private static NextMove understandingEstablished(Steered s) {
        var w = s.weighed();
        var snapshot = s.weighing().snapshot().ref();
        var pain = s.pain().ref();
        var established = w.established();
        var leader = w.of(established).orElseThrow();
        var refs = new ArrayList<String>();
        refs.add(snapshot);
        refs.add(pain);
        // What is established: a suggestion, a revision proposed after the pain in force (PAIN-…@m), or the pain.
        var kind = established.startsWith("SUG-") ? "SUGGESTION"
                : established.equals(w.pain()) ? "PAIN" : "REVISION";
        if (!"PAIN".equals(kind)) {
            refs.add(established);
        }
        leader.evidence().stream().limit(CONTRADICTING_NAMED).forEach(refs::add);
        var rationale = new LinkedHashMap<String, Object>();
        rationale.put("snapshot", snapshot);
        rationale.put("pain", w.pain());
        rationale.put("understanding", w.understanding().name());
        rationale.put("hypotheses", standings(w));
        rationale.put("leading", w.leading());
        rationale.put("margin", w.margin());
        rationale.put("closeness", w.closeness());
        rationale.put("question", null);
        rationale.put("established", established);
        rationale.put("establishedBy", w.establishedBy());
        rationale.put("considered", w.questions().size());
        var args = new LinkedHashMap<String, Object>();
        args.put("understanding", ESTABLISHED);
        args.put("established", established);
        args.put("establishedKind", kind);
        args.put("rationale", rationale);
        var then = switch (kind) {
            case "SUGGESTION" -> "Tell the expert where the validated evidence points; if they recognise it, their own "
                    + "words may revise " + pain + " (edrak.revise_pain, causedBy " + established + " and " + snapshot
                    + "), and a person with authority over the area confirms it.";
            case "REVISION" -> "The expert's own revision " + established + " is what the validated evidence holds: "
                    + "tell the expert so; it stays proposed until a person with authority over the area confirms the "
                    + "revision. Do not revise it again.";
            default -> "Tell the expert their pain stands on the validated evidence; they may reaffirm it in their "
                    + "words (edrak.reaffirm_pain, causedBy " + snapshot + ").";
        };
        var why = "EdrakQi's investigation of " + pain + " has reached a defensible understanding (" + snapshot
                + "): the validated evidence " + String.join(", ", w.establishedBy()) + " establishes " + established
                + " over " + w.hypotheses().stream().filter(h -> !h.ref().equals(established)
                        && h.live())
                .map(SyncNextMove::standingSaid).reduce((a, b) -> a + ", " + b).orElse("the others")
                + " (standing " + leader.standing() + ", margin " + w.margin() + "), with nothing validated against "
                + "it and no disputed ground. Stop asking about " + pain + ". " + then
                + " This move confirms nothing.";
        return new NextMove(INVESTIGATE, why, refs, List.of(), null, args, List.of(), ESTABLISHED);
    }

    private static List<Map<String, Object>> standings(com.isc.edrak.hypothesis.HypothesisWeighing.WeighedHypotheses w) {
        var out = new ArrayList<Map<String, Object>>();
        for (var h : w.hypotheses()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("ref", h.ref());
            m.put("kind", h.kind());
            m.put("state", h.state());
            m.put("answer", h.answer());
            m.put("standing", h.standing());
            m.put("support", h.support());
            m.put("against", h.against());
            m.put("contested", h.contested());
            m.put("missing", h.missing());
            m.put("advisorySupport", h.advisorySupport());
            m.put("advisoryAgainst", h.advisoryAgainst());
            m.put("evidence", h.evidence());
            // ADR-103 E: the distinct people its support comes from, and evidence inherited from an adopted suggestion.
            m.put("independentValidators", h.independentValidators());
            m.put("inherited", h.inherited());
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> question(com.isc.edrak.hypothesis.HypothesisWeighing.DiscriminatingQuestion q) {
        var m = new LinkedHashMap<String, Object>();
        // ADR-103 E: what triggered the question and how its answer changes the investigation.
        m.put("triggeredBy", q.triggeredBy());
        m.put("howItChangesTheInvestigation", q.howItChangesTheInvestigation());
        m.put("key", q.key());
        m.put("about", q.about());
        m.put("focus", q.focus().name());
        m.put("evidence", q.evidence());
        m.put("stanceRef", q.stanceRef());
        m.put("toward", q.toward());
        m.put("discrimination", q.discrimination());
        m.put("relevance", q.relevance());
        m.put("discount", q.discount());
        m.put("score", q.score());
        return m;
    }

    private static Boolean asBoolean(Object o) {
        return o instanceof Boolean b ? b : o == null ? null : Boolean.valueOf(String.valueOf(o));
    }

    /** The REL- refs a stance's provenance names ({@code relationship}, {@code relationships}). */
    private static List<String> relRefs(Map<String, Object> provenance) {
        var out = new ArrayList<String>();
        for (var key : List.of("relationship", "relationships", "rel")) {
            var v = provenance.get(key);
            if (v instanceof java.util.Collection<?> c) {
                c.forEach(x -> {
                    if (String.valueOf(x).startsWith("REL-") && !out.contains(String.valueOf(x))) {
                        out.add(String.valueOf(x));
                    }
                });
            } else if (v != null && String.valueOf(v).startsWith("REL-") && !out.contains(String.valueOf(v))) {
                out.add(String.valueOf(v));
            }
        }
        return out;
    }

    /** {@code SUG-… 0 (advisory +1/−0)}: a hypothesis's standing, by ref. */
    private static String standingSaid(com.isc.edrak.hypothesis.HypothesisWeighing.HypothesisStanding h) {
        var open = new ArrayList<String>();
        if (h.contested() > 0) {
            open.add(h.contested() + " disputed");
        }
        if (h.missing() > 0) {
            open.add(h.missing() + " missing");
        }
        if (h.advisorySupport() + h.advisoryAgainst() > 0) {
            open.add("advisory +" + h.advisorySupport() + "/−" + h.advisoryAgainst());
        }
        return h.ref() + " " + h.standing() + (open.isEmpty() ? "" : " (" + String.join(", ", open) + ")")
                + (h.answer() == null ? "" : " [answered " + h.answer() + "]");
    }

    /** What a question seeks, by ref. */
    private static String sought(com.isc.edrak.hypothesis.HypothesisWeighing.DiscriminatingQuestion q) {
        return switch (q.focus()) {
            case MISSING_EVIDENCE -> "facet " + q.evidence() + ", missing toward " + q.about();
            case CONTESTED -> "which side of the recorded contradiction on " + q.evidence() + " holds";
            case ADVISORY -> "whether the model's advisory reading " + q.stanceRef() + " of " + q.evidence()
                    + " toward " + q.toward() + " holds";
            case OPEN -> "the expert's answer to " + q.about() + " itself";
        };
    }

    /** The question an INVESTIGATE move puts to the expert, from Helix's words as Helix gave them. */
    static String investigateQuestion(String kind, String text, String because) {
        var said = clip(text, 240);
        return switch (kind == null ? "" : kind) {
            case "ALTERNATIVE" -> "Could what you describe be a symptom of something else — " + said
                    + "? What in your own cases would tell the two apart?";
            case "EXPERIMENT" -> "Has anything like this been tried — " + said + "?"
                    + (because == null ? "" : " It would show " + clip(because, 160) + ".")
                    + " What happened, or what would you expect?";
            default -> "An outside view challenges the pain as stated: " + said + ". Does that hold in your "
                    + "experience? What have you seen that says otherwise?";
        };
    }

    private static String investigateKind(String kind) {
        return switch (kind == null ? "" : kind) {
            case "ALTERNATIVE" -> "another explanation of it";
            case "EXPERIMENT" -> "an experiment that would test it";
            default -> "an evidence-backed challenge to it";
        };
    }

    /**
     * 2d. PROPOSE_SOLUTION (ADR-088), in a customer conversation: a pain of the person's stands on the record from
     * this conversation's topic, proposed or confirmed, and nothing from this conversation proposes how to remove it.
     * The weightiest first. Unlike the scope-closing CLOSE_WELL, proposing the pain does not switch it off: it is what
     * makes it stand (the manufacturing audit, finding 1).
     */
    private NextMove proposeSolution(AgentSession session, Pass pass, List<PainHere> pains) {
        if (!CUSTOMERS.contains(session.getAgentClass())) {
            return null;
        }
        var open = pains.stream().filter(p -> !p.solved()).toList();
        for (var pain : open) {
            if (pass.aside().contains(PROPOSE_SOLUTION + "|" + pain.ref())) {
                continue;
            }
            var args = new LinkedHashMap<String, Object>();
            args.put("sessionId", session.getPublicId());
            args.put("painRef", pain.ref());
            if (pain.experienceRef() != null) {
                args.put("experienceRef", pain.experienceRef());
            }
            var refs = new ArrayList<String>();
            refs.add(pain.ref());
            if (pain.experienceRef() != null) {
                refs.add(pain.experienceRef());
            }
            var why = "The person's pain " + pain.ref() + " " + quoted(clip(pain.statement(), QUOTE_SAID))
                    + " is on the record from this conversation" + (pains.size() > 1 && pain == pains.getFirst()
                    ? ", the weightiest of its " + pains.size() + " pains" : "") + ", and nothing they said removes it "
                    + "yet. Ask what would make it go away for them, and propose their answer with "
                    + "edrak.propose_solution against " + pain.ref() + ", in their words: REMEDY or EXTENSION when it "
                    + "changes an experience they already meet" + (pain.experienceRef() == null ? ""
                    : " (" + pain.experienceRef() + ")") + ", NEW_EXPERIENCE when it is something new.";
            return HandBack.of(PROPOSE_SOLUTION, why, refs, List.of(), "edrak.propose_solution", args, Map.of(
                    "quotes", "the person's own words on what would remove it, verbatim from their turns",
                    "howItRemovesThePain", "how the person says it removes " + pain.ref() + ", from their words"));
        }
        return null;
    }

    /** ADR-100 part C: an experience of the area has design alternatives waiting: ask the expert to judge them. */
    public static final String JUDGE_ALTERNATIVES = "JUDGE_ALTERNATIVES";

    /**
     * 2e. JUDGE_ALTERNATIVES (ADR-100 part C; V159), in a business agent's conversation (Nawaar's) with an area: an
     * experience of the area has two or more design alternatives (DAL-) proposed and none chosen. Ask the expert which
     * holds and why, and record their judgement with {@code edrak.record_decision} about the experience, naming the
     * alternatives — a proposed decision; choosing a design stays a person's act on the record. The move's refs are the
     * DAL- ids, so what caused it is those alternatives; known by the first. Newest experience first.
     */
    private NextMove judgeAlternatives(AgentSession session, Pass pass) {
        if (session.getAgentClass() != AgentClass.BUSINESS_AGENT) {
            return null;
        }
        var scope = session.getDomainScope();
        var area = scope == null || scope.isEmpty() || scope.getFirst() == null || scope.getFirst().isBlank() ? null
                : scope.getFirst().strip().toLowerCase(Locale.ROOT);
        // The kill switch and the scoped launch (EDRAK_MANUFACTURING_DRAFT_ALTERNATIVES[_AREAS]): never asked off, nor
        // in an area the launch does not name.
        var launch = alternativeSwitch == null ? null : alternativeSwitch.getIfAvailable();
        if (area == null || (launch != null && !launch.draftsIn(List.of(area)))) {
            return null;
        }
        for (var w : com.isc.edrak.alternative.DesignAlternatives.waitingIn(jdbc, area, session.getClearance(), 5)) {
            var refs = new ArrayList<String>(w.alternatives().stream().limit(4).toList());
            if (pass.aside().contains(JUDGE_ALTERNATIVES + "|" + refs.getFirst())) {
                continue;
            }
            refs.add(w.experienceRef());
            var args = new LinkedHashMap<String, Object>();
            args.put("domainCodes", List.of(area));
            args.put("experience", w.experienceRef());
            var why = w.experienceRef() + " has " + w.alternatives().size() + " design alternatives compared on the "
                    + "record (" + String.join(", ", w.alternatives()) + ") and none is chosen. Read them with their "
                    + "comparisons (GET /api/v1/experiences/" + w.experienceRef() + "/alternatives), put them to the "
                    + "expert, and ask which holds for the people it serves and why — what each leaves open, what it "
                    + "costs. Record their judgement with edrak.record_decision about " + w.experienceRef()
                    + ", naming the alternatives and why each other one was set aside, in their words. A person "
                    + "chooses the design on the record; the expert's judgement is what they choose from.";
            return HandBack.of(JUDGE_ALTERNATIVES, why, refs, List.of(), "edrak.record_decision", args, Map.of(
                    "decision", "which alternative the expert judges holds, in their words",
                    "rationale", "why, as the expert gave it",
                    "alternatives", "each other alternative and why it was set aside, as the expert said"));
        }
        return null;
    }

    /**
     * 1d. NEGOTIATION_RESPOND (ADR-088; ADR-074): a negotiation this agent is a party to waits on it. An OFFER delivered
     * into this conversation whose round is still current and that the agent has not answered — read it with
     * {@code edrak.get_negotiation}, then agree or counter that round; or a DECISION_REQUEST delivered here while the
     * negotiation is open and nothing recorded from this conversation since — record what the people decided with
     * {@code edrak.record_decision}. Newest first; an offer before a decision request. Known by the NEG- and its round
     * (or {@code DECISION}), so a new round is a new move.
     */
    private NextMove negotiationRespond(AgentSession session, List<Said> events) {
        NextMove decision = null;
        for (var i = events.size() - 1; i >= 0; i--) {
            var e = events.get(i);
            var offer = "OFFER".equals(e.type());
            if (!offer && !"DECISION_REQUEST".equals(e.type())) {
                continue;
            }
            var negotiation = str(e.detail().get("negotiationRef"));
            if (negotiation == null) {
                continue;
            }
            var rows = jdbc.queryForList("""
                    select n.state, n.current_round, n.pain_ref, n.experience_ref, n.domain_code,
                           exists (select 1 from negotiation_move m where m.negotiation_id = n.id
                                   and m.round = n.current_round and lower(m.agent_id) = lower(?)) as moved
                    from negotiation n where n.public_id = ?""", session.getAgentId(), negotiation);
            if (rows.isEmpty()) {
                continue;
            }
            var row = rows.getFirst();
            var state = String.valueOf(row.get("state"));
            if (!com.isc.edrak.negotiation.NegotiationState.OPEN_NAMES.contains(state)) {
                continue;
            }
            var round = ((Number) row.get("current_round")).intValue();
            var refs = new ArrayList<String>();
            refs.add(negotiation);
            refs.add(String.valueOf(row.get("pain_ref")));
            if (row.get("experience_ref") != null) {
                refs.add(String.valueOf(row.get("experience_ref")));
            }
            if (offer) {
                var offered = e.detail().get("round") instanceof Number n ? n.intValue() : -1;
                if (offered != round || Boolean.TRUE.equals(row.get("moved"))) {
                    continue;
                }
                var args = new LinkedHashMap<String, Object>();
                args.put("negotiationRef", negotiation);
                return HandBack.of(NEGOTIATION_RESPOND, "EdrakQi offered you " + negotiation + " round " + round
                        + ", a candidate experience for " + refs.get(1) + (row.get("experience_ref") == null
                        ? " (a new experience)" : " (" + row.get("experience_ref") + ")") + ", and it waits on your "
                        + "answer (" + state + "). Read it with edrak.get_negotiation, then agree with "
                        + "edrak.negotiation_agree (negotiationRef, round " + round + ", sessionId) or counter with "
                        + "edrak.negotiation_counter: the facets or references to change, why, and — for the people "
                        + "who met the pain — their words verbatim from this conversation. Agreeing proposes; a person "
                        + "with authority confirms or not. Silent, it goes on without you.", refs, List.of(),
                        "edrak.get_negotiation", args, null, "ROUND " + round, false);
            }
            if (decision != null || decidedSince(session, e.at())) {
                continue;
            }
            var facets = e.detail().get("facets") instanceof List<?> l ? l.stream()
                    .map(f -> f instanceof Map<?, ?> m ? str(m.get("code")) : null).filter(c -> c != null).toList()
                    : List.<String>of();
            var args = new LinkedHashMap<String, Object>();
            args.put("sessionId", session.getPublicId());
            if (row.get("domain_code") != null) {
                args.put("domainCodes", List.of(String.valueOf(row.get("domain_code"))));
            }
            decision = HandBack.of(NEGOTIATION_RESPOND, "EdrakQi asks, for " + negotiation + ", what only your people "
                    + "can decide" + (Boolean.TRUE.equals(e.detail().get("decisionMissing"))
                    ? ": no decision on the record explains why the experience is composed as it is" : "")
                    + (facets.isEmpty() ? "" : (Boolean.TRUE.equals(e.detail().get("decisionMissing")) ? ", and " : ": ")
                    + "the draft lacks " + String.join(", ", facets)) + ". Ask them, and record what they decided with "
                    + "edrak.record_decision (facet:<code> in its text for each facet it settles; their words verbatim "
                    + "in sourceQuotes), or what they observe with edrak.propose_knowledge. Only a person confirms it.",
                    refs, List.of(), "edrak.record_decision", args, Map.of(
                            "sourceQuotes", "the people's own words on it, verbatim from their turns"),
                    DECISION, false);
        }
        return decision;
    }

    /** Whether a decision or knowledge was proposed from this conversation since {@code at}. */
    private boolean decidedSince(AgentSession session, Instant at) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from tool_invocation where session_public_id = ?
                               and tool_name in ('edrak.record_decision', 'edrak.propose_knowledge')
                               and invoked_at >= ?)""", Boolean.class, session.getPublicId(),
                java.sql.Timestamp.from(at == null ? Instant.EPOCH : at)));
    }

    // ── continuity across channels (ADR-091) ──────────────────────────────

    /** Whether telling {@code told} to the session's agent was audited first; without it, nothing is told. */
    private boolean disclosed(AgentSession session, List<Initiation> told) {
        var source = initiations == null ? null : initiations.getIfAvailable();
        return source != null && source.disclose(session, told);
    }

    /** What the linked person speaking left open elsewhere, as the turn carries it; empty when none or unread. */
    private List<Initiation> initiationsOf(AgentSession session) {
        var source = initiations == null ? null : initiations.getIfAvailable();
        return source == null ? List.of() : source.forSession(session);
    }

    /**
     * 1e. RESUME_INITIATION (ADR-091; owner, 28 October 2026: "I want to resume what I have started on the Console on
     * the whatsapp channel"): the person speaking is a linked person and left something open in another conversation.
     * The newest such initiation not yet said here, with its next step handed back as that step's tool: the agent tells
     * the person what is open and, if they want to go on, continues from there, naming the same refs so it joins what
     * they started. Once per item and standing ({@link #RESUME_ONCE}); none of this conversation's own. One with work
     * for the person comes first; one that only awaits someone else ({@link #awaits}) only when none has, and it ranks
     * last.
     */
    private NextMove resumeInitiation(AgentSession session, Pass pass) {
        var open = pass.initiations() != null ? pass.initiations() : initiationsOf(session);
        NextMove waiting = null;
        for (var initiation : open) {
            var move = resume(session.getPublicId(), initiation, open.size());
            if (pass.aside().contains(key(move))) {
                continue;
            }
            if (!awaits(move)) {
                return move;
            }
            if (waiting == null) {
                waiting = move;
            }
        }
        return waiting;
    }

    /** The next steps where the person has nothing to answer: someone else confirms, qualifies, offers or builds. */
    static final Set<String> AWAITING = Set.of(OpenInitiations.AWAIT_CONFIRMATION, OpenInitiations.AWAIT_QUALIFICATION,
            OpenInitiations.AWAIT_OFFER, OpenInitiations.AWAIT_BUILD);

    /** Whether a resume only awaits someone else: it is told, never asked, and takes no slot above real work. */
    static boolean awaits(NextMove resume) {
        return RESUME_INITIATION.equals(resume.kind()) && resume.args() != null
                && AWAITING.contains(String.valueOf(resume.args().get("nextStep")));
    }

    /** The hand-back for one initiation: its next step's tool, filled where the record allows. */
    static NextMove resume(String sessionId, Initiation initiation, int open) {
        var step = initiation.nextStep();
        var refs = new ArrayList<String>();
        refs.add(initiation.ref());
        if (initiation.painRef() != null && !refs.contains(initiation.painRef())) {
            refs.add(initiation.painRef());
        }
        if (initiation.experienceRef() != null && !refs.contains(initiation.experienceRef())) {
            refs.add(initiation.experienceRef());
        }
        var experience = OpenInitiations.EXPERIENCE.equals(initiation.kind()) ? initiation.ref()
                : initiation.experienceRef();
        var args = new LinkedHashMap<String, Object>();
        var from = new LinkedHashMap<String, String>();
        String tool = null;
        var facet = step.facet();
        switch (step.code()) {
            case OpenInitiations.PROPOSE_EXPERIENCE -> {
                tool = "edrak.propose_experience";
                args.put("sessionId", sessionId);
                if (initiation.area() != null) {
                    args.put("domainCodes", List.of(initiation.area()));
                }
                from.put("sourceQuotes", "the person's own words describing it, verbatim from their turns here");
            }
            case OpenInitiations.PROPOSE_SOLUTION -> {
                tool = "edrak.propose_solution";
                args.put("sessionId", sessionId);
                args.put("painRef", OpenInitiations.PAIN.equals(initiation.kind()) ? initiation.ref()
                        : initiation.painRef());
                if (experience != null) {
                    args.put("experienceRef", experience);
                }
                from.put("quotes", "the person's own words on what would remove it, verbatim from their turns here");
            }
            case OpenInitiations.PROPOSE_TRANSACTION_PATTERN -> {
                tool = "edrak.propose_transaction_pattern";
                args.put("sessionId", sessionId);
                if (initiation.area() != null) {
                    args.put("domainCodes", List.of(initiation.area()));
                }
                if (experience != null) {
                    args.put("experienceRefs", List.of(experience));
                }
                if (OpenInitiations.TRANSACTION_PATTERN.equals(initiation.kind())) {
                    args.put("supersedes", initiation.ref());
                }
                from.put("name", "what the person calls how value changes hands"
                        + (experience == null ? "" : " in " + experience));
                from.put("summary", "what is transacted, in one sentence, from the person's words");
                TXP_FIELDS.getOrDefault(facet, List.of()).forEach(f -> from.put(f, TXP_FIELD_FROM.get(f)));
                from.put("sourceQuotes", "the person's words on it, verbatim from their turns here");
            }
            case OpenInitiations.FILL_FACET -> {
                if ("pain".equals(facet)) {
                    tool = "edrak.propose_pain";
                    args.put("sessionId", sessionId);
                    args.put("experienceRef", experience);
                    args.put("domain", initiation.area());
                } else if ("journey".equals(facet)) {
                    tool = "edrak.propose_assembly";
                    args.put("experience", experience);
                    from.put("steps", "the steps the person describes for " + experience + ", start to finish");
                } else if (CARRIED_BY.containsKey(facet)) {
                    tool = "edrak.propose_experience";
                    args.put("sessionId", sessionId);
                    CARRIED_BY.get(facet).forEach(f -> from.put(f, FACET_FIELDS.get(f)));
                    from.put("sourceQuotes", "the person's words on " + facet + ", verbatim from their turns here");
                } else {
                    tool = "edrak.propose_knowledge";
                    args.put("sessionId", sessionId);
                    args.put("concepts", List.of(ExperienceFacets.EXPERIENCE_TAG_PREFIX + experience,
                            ExperienceFacets.TAG_PREFIX + facet));
                    if (initiation.area() != null) {
                        args.put("domains", List.of(initiation.area()));
                    }
                    from.put("content", "the person's words on " + facet + ", verbatim");
                    from.put("sourceQuotes", "the person's words on " + facet + ", verbatim from their turns here");
                }
            }
            case OpenInitiations.RESUME_CONVERSATION -> {
                tool = "edrak.propose_pain";
                args.put("sessionId", sessionId);
                from.put("statement", "the pain in the person's own words as they say it now, verbatim from one of "
                        + "their turns in this conversation");
            }
            default -> {
                // Awaiting a person or EdrakQi: nothing to call, only to tell.
            }
        }
        // EdrakQi's marks for what this resumes; not parameters of the tool.
        args.put("resumes", refs);
        if (initiation.sessionRef() != null) {
            args.put("sessionRef", initiation.sessionRef());
        }
        args.put("nextStep", step.code());
        var where = initiation.via() == null ? "elsewhere"
                : OpenInitiations.VIA_CONSOLE.equals(initiation.via()) ? "on the EdrakQi console"
                : "with " + initiation.via();
        var what = OpenInitiations.CONVERSATION.equals(initiation.kind())
                ? "a conversation (" + initiation.ref() + ", opened " + day(initiation.at()) + ", "
                + initiation.turns() + " of their turns) with nothing on the record yet"
                : "the " + initiation.kind().toLowerCase(Locale.ROOT).replace('_', ' ') + " " + initiation.ref() + ", "
                + initiation.state() + (initiation.area() == null ? "" : ", in " + initiation.area())
                + (initiation.sessionRef() == null ? "" : ", from " + initiation.sessionRef());
        var why = "The person speaking is linked to their EdrakQi account and started this " + where + ": " + what
                + ". Next on its line: " + step.say() + " Tell them what they left open and ask whether they want to "
                + "go on with it now; if they do, continue from that step here, in their words, naming "
                + String.join(" and ", refs) + " so it joins what they started — never file it again as new."
                + (open > 1 ? " " + (open - 1) + " more open initiation(s) of theirs are in edrakqi.initiations." : "");
        return HandBack.of(RESUME_INITIATION, why, refs, List.of(), tool, args, from.isEmpty() ? null : from,
                initiation.state() + ":" + step.code(), false);
    }

    private static String day(Instant at) {
        return at == null ? "earlier" : at.toString().substring(0, 10);
    }

    // ── what EdrakQi says ─────────────────────────────────────────────────

    /**
     * One or two sentences to the agent — the first two moves — and the guardrail when the person said they do not
     * know; in Arabic when the person speaks Arabic. The person's words are quoted as they said them. The moves it is
     * given are the current topic's only ({@link TopicScope}): a say never mixes two topics, as SES-00000995's did.
     */
    static String say(List<NextMove> moves, boolean guard, boolean arabic) {
        var said = new ArrayList<String>();
        for (var move : moves.subList(0, Math.min(2, moves.size()))) {
            var fill = move.toFill().stream().map(EdrakQiTurn.ToFill::field).toList();
            var sentence = arabic ? arabic(move) : english(move);
            if (!fill.isEmpty() && !CLOSE_WELL.equals(move.kind()) && !LANDSCAPE.equals(move.kind())) {
                // What the hand-back leaves is said where the agent reads first (a closing and a landscape gap say
                // it in their why, which is their say).
                sentence += arabic ? " ما زال عليك ملء: " + String.join("، ", fill) + "."
                        : " Still to fill: " + String.join(", ", fill) + ".";
            }
            said.add(sentence);
        }
        if (guard) {
            said.add(arabic ? "إذا قال الشخص إنه لا يعرف فسجّله أمراً لم يُحسم؛ لا تقترح عليه سياسة من عندك."
                    : "If the person says they don't know, record it as undecided; don't propose a policy for them.");
        }
        return String.join(" ", said);
    }

    private static String english(NextMove m) {
        return switch (m.kind()) {
            case PROPOSE_UNRECORDED -> PAIN_FIRST.equals(m.mark())
                    ? "The person described what they want built (" + quoted(clip(first(m.quotes()), QUOTE_SAID))
                    + ") and no pain from this conversation is on record: ask what problem it removes, and for whom, "
                    + "and propose that with edrak.propose_pain in their words; then the solution."
                    : "The person said " + quoted(clip(first(m.quotes()), QUOTE_SAID))
                    + " and nothing proposed from this conversation holds it: propose it with " + m.tool()
                    + ", in their words.";
            case RESOLVE_CONTRADICTION -> "The person answered the same question twice, differently ("
                    + quoted(clip(first(m.quotes()), 80)) + ", then " + quoted(clip(last(m.quotes()), 80))
                    + "): ask once which holds, quoting both.";
            // Already in the conversation's language, naming the services as the record does.
            case LANDSCAPE -> m.why();
            case USE_EXPERIENCE -> "This matches " + first(m.refs()) + ", a confirmed experience: show it to the "
                    + "person and ask what is different for them.";
            case EXPERT_PAIN_PROBE -> "Domain experts (via Nawaar) hold a pain close to what this person describes ("
                    + first(m.refs()) + ", in " + areaOf(m) + "): ask whether they meet it, in their own words; never "
                    + "offer it as theirs. If the customer confirms in their own words, file it with "
                    + "edrak.propose_pain and corroborates=" + first(m.refs()) + ".";
            case FILL_FACET -> first(m.refs()) + " still lacks " + facetOf(m) + ": ask the person, and propose "
                    + "what they say in their words.";
            case HELIX_SUGGESTS -> "Helix (an outside agent) has a suggestion" + (m.args() == null ? ""
                    : " for " + facetOf(m)) + " (" + first(m.refs()) + "): ask the person how it is for them, in "
                    + "their words; never offer it as fact.";
            case VISION_EVIDENCE -> "Higher management's vision " + first(m.refs()) + " applies here and nothing "
                    + "confirmed addresses it: ask what it needs.";
            case ANSWER_INTERVENTION -> "An intervention of EdrakQi's blocks this conversation: read it, act, and "
                    + "acknowledge it.";
            case CLOSE_WELL -> closesScope(m) || completes(m) ? m.why() : "The person asks what happens next: tell "
                    + "them truthfully what is on the record and who reviews it; promise no date, and mention no "
                    + "approval EdrakQi has not named.";
            case PROPOSE_EXPERIENCE -> (painOf(m) == null ? "No experience is in play"
                    + (suggestionOf(m) == null ? "" : " and Helix (an outside agent) suggests one seen elsewhere ("
                    + suggestionOf(m) + ")") : "The person's pain " + painOf(m) + " stands and no experience is in play")
                    + ": ask what should happen for them instead, and propose it with edrak.propose_experience in "
                    + "their words.";
            case PROPOSE_SOLUTION -> "The person's pain " + firstOf(m, "PAIN-") + " has no solution from them yet: ask what "
                    + "would make it go away, and propose it with edrak.propose_solution in their words.";
            case INVESTIGATE -> ESTABLISHED.equals(m.mark()) ? "EdrakQi's investigation of " + firstOf(m, "PAIN-")
                    + " has reached a defensible understanding (" + first(m.refs()) + "): stop asking about it, and "
                    + (revisionEstablished(m) != null ? "tell the expert the validated evidence holds their revision "
                    + revisionEstablished(m) + "; a person confirms the revision."
                    : "tell the expert where the validated evidence points; a person confirms anything that follows.")
                    : "Helix (an outside agent) challenges the expert's pain (" + first(m.refs()) + "), and "
                    + "EdrakQi checked it against its memory: put the question to the expert, as its view, and record "
                    + "their answer with edrak.suggestion_outcome."
                    + (snapshotOf(m) == null ? "" : " Of the competing hypotheses (" + snapshotOf(m)
                    + "), it is the question that best separates the leading ones.");
            case RESOLVED_ELSEWHERE -> "Helix (an outside agent) judged " + first(m.refs()) + " core and names "
                    + "experiences built elsewhere that resolve it: ask the person, as its view, to confirm whether "
                    + "theirs is that pain, and propose what they would want with edrak.propose_solution in their "
                    + "words.";
            case STRENGTHEN_PAIN -> "Helix (an outside agent) did not judge " + first(m.refs()) + " both real and "
                    + "core, so it stays proposed: tell the person, as its view, and ask them to say more or reword it "
                    + "with edrak.revise_pain in their words; it is weighed again.";
            case CONFIRM_PERSONA -> first(m.refs()) + " is held back because nobody has confirmed the audience "
                    + firstOf(m, "PSN-") + " it names, and Helix (an outside agent) suggested a definition: tell the "
                    + "person how Helix describes them, as its view; if they agree, confirm it with "
                    + "edrak.confirm_persona, and if not, propose theirs with edrak.propose_persona.";
            case RECOGNISE_SIMILAR_PAIN -> "Helix (an outside agent) weighed " + first(m.refs()) + " and names pains "
                    + "like it met elsewhere: tell the person, as its view, and ask whether one says theirs better; "
                    + "their words stay the record.";
            case EXPLAIN_REASONING -> first(m.refs()) + " was proposed in this conversation and nothing yet says why it "
                    + "should work this way: ask the person why — what it avoids, what it protects, what they tried "
                    + "before — and record their reasons with edrak.record_decision about it, in their words.";
            case RESUME_INITIATION -> "The person left " + first(m.refs()) + " open in another conversation (next: "
                    + nextStepOf(m) + "): tell them, and go on from it if they want, naming it.";
            case NEGOTIATION_RESPOND -> DECISION.equals(m.mark()) ? "EdrakQi asks, for " + first(m.refs()) + ", what "
                    + "your people decide: record it with edrak.record_decision."
                    : first(m.refs()) + " waits on your answer (" + m.mark() + "): read it with "
                    + "edrak.get_negotiation, then agree or counter.";
            default -> m.why();
        };
    }

    private static String arabic(NextMove m) {
        return switch (m.kind()) {
            case PROPOSE_UNRECORDED -> PAIN_FIRST.equals(m.mark())
                    ? "وصف الشخص ما يريد بناءه (" + quoted(clip(first(m.quotes()), QUOTE_SAID)) + ") ولا ألم من هذه "
                    + "المحادثة مسجَّل بعد: اسأله أي مشكلة يزيلها ولمن، واقترحها عبر edrak.propose_pain بكلماته هو؛ ثم الحل."
                    : "قال الشخص " + quoted(clip(first(m.quotes()), QUOTE_SAID))
                    + " ولا يحمله شيء مقترح من هذه المحادثة: اقترحه عبر " + m.tool() + " بكلماته هو.";
            case RESOLVE_CONTRADICTION -> "أجاب الشخص عن السؤال نفسه مرتين بجوابين مختلفين ("
                    + quoted(clip(first(m.quotes()), 80)) + " ثم " + quoted(clip(last(m.quotes()), 80))
                    + "): اسأله مرة واحدة أيهما الصحيح، واذكر الجوابين.";
            case LANDSCAPE -> m.why();
            case USE_EXPERIENCE -> "هذا يطابق " + first(m.refs()) + "، تجربة مؤكَّدة: اعرضها على الشخص واسأله ما "
                    + "المختلف عنده.";
            case EXPERT_PAIN_PROBE -> "لدى خبراء المجال (عبر نوّار) ألم قريب مما يصفه الشخص (" + first(m.refs())
                    + "، في " + areaOf(m) + "): اسأله هل يواجهه، بكلماته هو؛ ولا تقدّمه على أنه كلامه. إن أكّده "
                    + "العميل بكلماته هو، فسجّله عبر edrak.propose_pain مع corroborates=" + first(m.refs()) + ".";
            case FILL_FACET -> "ما زال ينقص " + first(m.refs()) + " جانب " + facetOf(m)
                    + ": اسأل الشخص عنه واقترح ما يقوله بكلماته.";
            case HELIX_SUGGESTS -> "لدى Helix (وكيل خارجي) اقتراح" + (m.args() == null ? "" : " عن جانب " + facetOf(m))
                    + " (" + first(m.refs()) + "): اسأل الشخص كيف هو الأمر عنده بكلماته، ولا تقدّمه كحقيقة.";
            case VISION_EVIDENCE -> "رؤية الإدارة العليا " + first(m.refs()) + " تنطبق هنا ولا شيء مؤكَّد يعالجها: "
                    + "اسأل عمّا تحتاجه.";
            case ANSWER_INTERVENTION -> "تدخّل من إدراك يوقف هذه المحادثة: اقرأه وتصرّف ثم أكّد استلامه.";
            case CLOSE_WELL -> closesScope(m) || completes(m) ? m.why()
                    : "الشخص يسأل ماذا بعد: قل له بصدق ما المحفوظ في السجل "
                    + "ومن يراجعه؛ لا تعِد بموعد ولا تذكر موافقة لم يسمّها إدراك.";
            case PROPOSE_EXPERIENCE -> (painOf(m) == null ? "لا توجد تجربة قيد العمل"
                    + (suggestionOf(m) == null ? "" : "، ولدى Helix (وكيل خارجي) اقتراح بتجربة رآها في مكان آخر ("
                    + suggestionOf(m) + ")") : "ألم الشخص " + painOf(m) + " مسجَّل ولا توجد تجربة قيد العمل")
                    + ": اسأله ماذا يجب أن يحدث له بدلاً من ذلك، واقترحه عبر edrak.propose_experience بكلماته هو.";
            case PROPOSE_SOLUTION -> "ألم الشخص " + firstOf(m, "PAIN-") + " ليس له حلّ منه بعد: اسأله ما الذي يزيله، "
                    + "واقترحه عبر edrak.propose_solution بكلماته هو.";
            case INVESTIGATE -> ESTABLISHED.equals(m.mark()) ? "بلغ تحقيق إدراك في " + firstOf(m, "PAIN-")
                    + " فهماً يمكن الدفاع عنه (" + first(m.refs()) + "): توقّف عن السؤال عنه، "
                    + (revisionEstablished(m) != null ? "وأخبر الخبير أن الدليل المُصادَق عليه يثبت مراجعته "
                    + revisionEstablished(m) + "؛ ويؤكّد شخصٌ المراجعة."
                    : "وأخبر الخبير إلى أين يشير الدليل المُصادَق عليه؛ وأيّ تأكيد يلي ذلك يقوم به شخص.")
                    : "يعترض Helix (وكيل خارجي) على ألم الخبير (" + first(m.refs()) + ")، وقد قارنه إدراك "
                    + "بذاكرته: اطرح السؤال على الخبير على أنه رأي Helix، وسجّل جوابه عبر edrak.suggestion_outcome."
                    + (snapshotOf(m) == null ? "" : " ومن بين الفرضيات المتنافسة (" + snapshotOf(m)
                    + ")، هذا هو السؤال الذي يفرّق بين أرجحها على أفضل وجه.");
            case RESOLVED_ELSEWHERE -> "عدّ Helix (وكيل خارجي) الألم " + first(m.refs()) + " ألماً جوهرياً وذكر "
                    + "تجارب بُنيت في أماكن أخرى تعالجه: اسأل الشخص، على أنه رأي Helix، أن يؤكّد هل ألمه هو ذلك الألم، "
                    + "واقترح ما يريده عبر edrak.propose_solution بكلماته هو.";
            case STRENGTHEN_PAIN -> "لم يعدّ Helix (وكيل خارجي) الألم " + first(m.refs()) + " حقيقياً وجوهرياً معاً، "
                    + "فيبقى مقترحاً: أخبر الشخص بذلك على أنه رأي Helix، واطلب منه أن يقول المزيد أو يعيد صياغته عبر "
                    + "edrak.revise_pain بكلماته هو؛ ثم يُوزن من جديد.";
            case CONFIRM_PERSONA -> "الألم " + first(m.refs()) + " معلَّق لأن أحداً لم يؤكّد الجمهور " + firstOf(m, "PSN-")
                    + " الذي يذكره، وقد اقترح Helix (وكيل خارجي) تعريفاً له: أخبر الشخص كيف يصفه Helix على أنه رأيه؛ "
                    + "فإن وافق فأكّده عبر edrak.confirm_persona، وإلا فاقترح تعريفه هو عبر edrak.propose_persona.";
            case RECOGNISE_SIMILAR_PAIN -> "وزن Helix (وكيل خارجي) الألم " + first(m.refs()) + " وذكر آلاماً تشبهه "
                    + "في أماكن أخرى: أخبر الشخص بها على أنها رأيه، واسأله هل يعبّر أحدها عن ألمه أفضل؛ وتبقى كلماته هو "
                    + "السجل.";
            case EXPLAIN_REASONING -> "اقتُرحت التجربة " + first(m.refs()) + " في هذه المحادثة ولا شيء يقول بعدُ لماذا "
                    + "يجب أن تعمل هكذا: اسأل الشخص لماذا — ماذا تتجنّب، وماذا تحمي، وماذا جرّبوا قبلها — وسجّل أسبابه "
                    + "عبر edrak.record_decision عنها، بكلماته هو.";
            case RESUME_INITIATION -> "ترك الشخص " + first(m.refs()) + " مفتوحاً في محادثة أخرى (الخطوة التالية: "
                    + nextStepOf(m) + "): أخبره بذلك، وأكمل منه إن أراد، مع ذكره.";
            case NEGOTIATION_RESPOND -> DECISION.equals(m.mark()) ? "يسألك إدراك، بخصوص " + first(m.refs())
                    + "، عمّا يقرّره أهل الشأن: سجّله عبر edrak.record_decision."
                    : first(m.refs()) + " ينتظر جوابك (" + m.mark() + "): اقرأه عبر edrak.get_negotiation ثم وافق أو "
                    + "قدّم عرضاً مقابلاً.";
            default -> m.why();
        };
    }

    /** The move's pain ({@code PAIN-}), or null when it has none: a summary never calls another record a pain. */
    private static String painOf(NextMove m) {
        return m.refs().stream().filter(r -> r.startsWith("PAIN-")).findFirst().orElse(null);
    }

    /** The move's first Helix suggestion ({@code SUG-}), or null. */
    private static String suggestionOf(NextMove m) {
        return m.refs().stream().filter(r -> r.startsWith("SUG-")).findFirst().orElse(null);
    }

    /** The first of a move's refs with this prefix; the first ref when none has it. */
    private static String firstOf(NextMove m, String prefix) {
        return m.refs().stream().filter(r -> r.startsWith(prefix)).findFirst().orElse(first(m.refs()));
    }

    /** The proposed revision ({@code PAIN-…@m}) a stopping INVESTIGATE says is established; null otherwise. */
    static String revisionEstablished(NextMove m) {
        return m.args() != null && "REVISION".equals(m.args().get("establishedKind")) && m.args().get("established")
                != null ? String.valueOf(m.args().get("established")) : null;
    }

    /** The hypothesis snapshot an INVESTIGATE move was chosen from (ADR-102 part C); null when it was not steered. */
    static String snapshotOf(NextMove m) {
        return m.args() != null && m.args().get("rationale") instanceof Map<?, ?> r && r.get("snapshot") != null
                ? String.valueOf(r.get("snapshot")) : null;
    }

    private static String nextStepOf(NextMove m) {
        return m.args() != null && m.args().get("nextStep") != null ? String.valueOf(m.args().get("nextStep"))
                : "its next step";
    }

    private static String areaOf(NextMove m) {
        return m.args() != null && m.args().get("domain") != null ? String.valueOf(m.args().get("domain")) : "its area";
    }

    private static String facetOf(NextMove m) {
        if (FILL_FACET.equals(m.kind()) && m.mark() != null) {
            return m.mark();
        }
        if (m.args() != null && m.args().get("concepts") instanceof List<?> concepts) {
            for (var c : concepts) {
                var s = String.valueOf(c);
                if (s.startsWith(ExperienceFacets.TAG_PREFIX)) {
                    return s.substring(ExperienceFacets.TAG_PREFIX.length());
                }
            }
        }
        return "a facet";
    }

    /** What the agenda is, for whether it changed: each move's kind, objects and words, and the guardrail. */
    static String agenda(List<NextMove> moves, boolean guard) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var m : moves) {
                digest.update((m.kind() + "|" + String.join(",", m.refs()) + "|" + String.join("\n", m.quotes())
                        + "|" + (m.args() == null ? "" : String.valueOf(m.args().get("concepts")))
                        + (m.mark() == null ? "" : "|" + m.mark()) + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            digest.update((guard ? "UNDECIDED" : "").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String quoted(String s) {
        return "“" + (s == null ? "" : s) + "”";
    }

    private static String first(List<String> l) {
        return l.isEmpty() ? "" : l.getFirst();
    }

    private static String last(List<String> l) {
        return l.isEmpty() ? "" : l.getLast();
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    static String clip(String s, int most) {
        if (s == null) {
            return "";
        }
        var flat = s.strip().replaceAll("\\s+", " ");
        if (flat.length() <= most) {
            return flat;
        }
        var end = Character.isHighSurrogate(flat.charAt(most - 2)) ? most - 2 : most - 1;
        return flat.substring(0, end) + "…";
    }
}
