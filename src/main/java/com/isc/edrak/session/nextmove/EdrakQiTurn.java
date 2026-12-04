package com.isc.edrak.session.nextmove;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * EdrakQi's turn, in the answer to a sync: what it says to the agent, and the moves it directs, ranked.
 *
 * <p>SES-00000638, 10 and 19 October 2026: Labeeb drove a health consultation alone for 361 turns. Each of its 249
 * syncs was answered with a bare receipt, the core pain (patients wait three to four hours amid crowding) was never
 * proposed, and a confirmed experience recalled twice was never shown to the person. EdrakQi held what the agent
 * needed and said none of it where the agent was listening. Now every sync's answer carries this, or null when there
 * is nothing to say.
 *
 * @param say           one or two sentences to the agent, in EdrakQi's voice and in the conversation's language where
 *                      it can (Arabic when the person speaks Arabic); never words for the person's mouth
 * @param moves         at most three, most important first, each still open: once the agent acts, it is gone
 * @param agendaVersion the session log's sequence of the {@code EDRAKQI_TURN} event that recorded this agenda; the
 *                      same number on the next sync means nothing changed
 * @param initiations   what the person speaking — a linked person, relayed — started in another conversation and left
 *                      open, newest first, at most five (ADR-091): only their own, within this session's ceiling, and
 *                      none of this conversation's. Null when the speaker is not a linked person or nothing is open.
 *                      Never written to the session's log: read afresh for the answer
 * @param previousAgendaVersion under protocol 1.2 only (audit backlog item 6, 3 November 2026): the
 *                      {@code agendaVersion} of the agenda this one replaced — the sequence of the previous
 *                      {@code EDRAKQI_TURN} — so the agent links one agenda to the one before without diffing; null for
 *                      the session's first agenda, and never sent under 1.1
 */
public record EdrakQiTurn(String say, List<NextMove> moves, long agendaVersion,
                          @JsonProperty(required = false)
                          List<com.isc.edrak.session.continuity.Initiation> initiations,
                          @JsonProperty(required = false) @JsonInclude(JsonInclude.Include.NON_NULL)
                          Long previousAgendaVersion) {

    public EdrakQiTurn {
        moves = moves == null ? List.of() : List.copyOf(moves);
        initiations = initiations == null || initiations.isEmpty() ? null : List.copyOf(initiations);
    }

    /** A turn that carries no initiations: every turn before ADR-091. */
    public EdrakQiTurn(String say, List<NextMove> moves, long agendaVersion) {
        this(say, moves, agendaVersion, null, null);
    }

    /** A turn that does not link the agenda before it: every turn before audit backlog item 6. */
    public EdrakQiTurn(String say, List<NextMove> moves, long agendaVersion,
                       List<com.isc.edrak.session.continuity.Initiation> initiations) {
        this(say, moves, agendaVersion, initiations, null);
    }

    /**
     * The turn as protocol 1.1 has it on the wire: without what each move was caused by and without the agenda before
     * it. The stored {@code EDRAKQI_TURN} keeps both whatever the protocol.
     */
    public EdrakQiTurn plain() {
        if (previousAgendaVersion == null && moves.stream().allMatch(m -> m.causedBy() == null)) {
            return this;
        }
        return new EdrakQiTurn(say, moves.stream().map(m -> m.withCausedBy(null)).toList(), agendaVersion,
                initiations, null);
    }

    /**
     * One move EdrakQi directs.
     *
     * @param kind   PROPOSE_UNRECORDED, RESOLVE_CONTRADICTION, NEGOTIATION_RESPOND, RESUME_INITIATION, LANDSCAPE,
     *               USE_EXPERIENCE, PROPOSE_EXPERIENCE, PROPOSE_SOLUTION, EXPERT_PAIN_PROBE, FILL_FACET, HELIX_SUGGESTS,
     *               VISION_EVIDENCE, ANSWER_INTERVENTION or CLOSE_WELL (ADR-088 added NEGOTIATION_RESPOND,
     *               PROPOSE_EXPERIENCE and PROPOSE_SOLUTION, ADR-091 RESUME_INITIATION, ADR-100 INVESTIGATE — its
     *               {@code args} carry the question for the expert and what would change the hypothesis, its mark
     *               the kind Helix offered; ADR-102 part C adds {@code args.rationale} — the hypotheses weighed, the
     *               evidence sought, the score and runner-up, what each answer would change — and the snapshot
     *               {@code HYP-} among its refs, and the mark {@code ESTABLISHED} on the move that stops investigating
     *               a pain whose understanding validated evidence established; an agent reads any kind it does not
     *               know by its why)
     * @param why    why this move, now, in a sentence (a LANDSCAPE move's in the conversation's language, as it
     *               names the services)
     * @param refs   the objects it is about: an intervention, an experience, a pain, a request, a vision statement,
     *               a service, a transaction pattern, a Helix suggestion
     * @param quotes the person's words it rests on, verbatim from this conversation's turns
     * @param tool   the tool to make it with, when one makes it
     * @param args   where that call starts: every argument EdrakQi can fill from the record. A CLOSE_WELL's
     *               {@code closing} (SCOPE, COMPLETE or ANSWER_NEXT) is EdrakQi's mark for which closing it is, and a
     *               RESUME_INITIATION's {@code resumes}, {@code sessionRef} and {@code nextStep} say what it resumes;
     *               neither is a parameter of the tool
     * @param toFill with {@code tool}, each required argument of it that {@code args} leaves out — what only the
     *               person can say (a title, the content, the classification), or the agent's own (a request id) —
     *               and what to fill it from. {@code args} and {@code toFill} together name every required
     *               argument of the tool (SES-00001000: hand-backs left fields out without saying so, and the same
     *               proposal was refused again and again)
     * @param mark   what the move is about beyond its refs, and so known by across syncs: a LANDSCAPE move's gap
     *               ({@code ISLAND:SVC-…}, {@code FEW_SERVICES:3}), a FILL_FACET's facet code, a NEGOTIATION_RESPOND's
     *               {@code ROUND <n>} or {@code DECISION}, a RESUME_INITIATION's {@code <state>:<next step>}; never an
     *               argument of the tool
     * @param causedBy what made this move part of the agenda, at most {@value Cause#MOST} (audit backlog item 6,
     *               protocol 1.2 only): a move new to this agenda names the inputs it was built from — an ENR-
     *               answered, a SUG-, a session event or turn, a governed record, or the RULE that made it when
     *               nothing outside did; a move unchanged from the agenda before is {@code CARRIED} with that agenda's
     *               sequence. Metadata, never prose; null on a move not attributed, and never sent under 1.1
     */
    public record NextMove(String kind, String why, List<String> refs, List<String> quotes,
                           @JsonProperty(required = false) String tool,
                           @JsonProperty(required = false) Map<String, Object> args,
                           @JsonProperty(required = false) List<ToFill> toFill,
                           @JsonProperty(required = false) String mark,
                           @JsonProperty(required = false) @JsonInclude(JsonInclude.Include.NON_NULL)
                           List<Cause> causedBy) {

        public NextMove {
            refs = refs == null ? List.of() : List.copyOf(refs);
            quotes = quotes == null ? List.of() : List.copyOf(quotes);
            toFill = toFill == null ? List.of() : List.copyOf(toFill);
            causedBy = causedBy == null ? null
                    : List.copyOf(causedBy.subList(0, Math.min(Cause.MOST, causedBy.size())));
        }

        /** A move not attributed: as every move was worked out before audit backlog item 6. */
        public NextMove(String kind, String why, List<String> refs, List<String> quotes, String tool,
                        Map<String, Object> args, List<ToFill> toFill, String mark) {
            this(kind, why, refs, quotes, tool, args, toFill, mark, null);
        }

        /** The same move, with what caused it (null: not attributed). */
        public NextMove withCausedBy(List<Cause> causes) {
            return new NextMove(kind, why, refs, quotes, tool, args, toFill, mark, causes);
        }

        /** A move with nothing left to fill and no mark: as every move was before hand-backs named what they leave. */
        public NextMove(String kind, String why, List<String> refs, List<String> quotes, String tool,
                        Map<String, Object> args) {
            this(kind, why, refs, quotes, tool, args, List.of(), null);
        }

        /**
         * What the move asks the agent to reveal from the conversation, as EdrakQi's parts name it (ADR-094): a
         * PAIN, a FACET (its code), the PATTERN (a money, trust or dispute facet), an EXPERIENCE, a SOLUTION, a
         * SERVICE, the ANSWER that holds between two, the EVIDENCE a vision statement asks for, the WORDS not yet
         * recorded, whether the person RECOGNISES Helix's suggestion, or the REASONING behind an experience the
         * conversation proposed (ADR-012 amendment 1), or whether the person agrees with the definition of a PERSONA
         * Helix suggested (ADR-103 amendment 1a). Null for a move that reveals nothing
         * (answer an intervention, respond to a negotiation, resume, close well).
         */
        @JsonProperty("reveal")
        public Reveal reveal() {
            return switch (kind == null ? "" : kind) {
                case "FILL_FACET" -> new Reveal(
                        mark != null && com.isc.edrak.review.ExperienceFacets.PATTERN_ONLY.contains(mark) ? "PATTERN" : "FACET",
                        mark, first("EXP-"));
                case "PROPOSE_EXPERIENCE" -> new Reveal("EXPERIENCE", null, first("PAIN-"));
                case "USE_EXPERIENCE" -> new Reveal("EXPERIENCE", null, first("EXP-"));
                case "PROPOSE_SOLUTION" -> new Reveal("SOLUTION", null, first("PAIN-"));
                case "EXPERT_PAIN_PROBE" -> new Reveal("PAIN", null, first("PAIN-"));
                case "PROPOSE_UNRECORDED" -> new Reveal("WORDS", null, null);
                case "RESOLVE_CONTRADICTION" -> new Reveal("ANSWER", null, refs.isEmpty() ? null : refs.getFirst());
                case "LANDSCAPE" -> new Reveal("SERVICE", mark, first("SVC-"));
                case "VISION_EVIDENCE" -> new Reveal("EVIDENCE", null, refs.isEmpty() ? null : refs.getFirst());
                case "HELIX_SUGGESTS" -> new Reveal("RECOGNISES", null, first("SUG-"));
                // 1 November 2026: whether one of the pains Helix names like this one says the person's better.
                case "RECOGNISE_SIMILAR_PAIN" -> new Reveal("RECOGNISES", null, first("PAIN-"));
                // 6 November 2026: whether the person's pain is the one Helix says was resolved elsewhere, and what
                // of that resolution they would want here.
                case "RESOLVED_ELSEWHERE" -> new Reveal("SOLUTION", null, first("PAIN-"));
                // ADR-103 amendment 1: what the person adds to a pain Helix did not judge real and core.
                case "STRENGTHEN_PAIN" -> new Reveal("PAIN", null, first("PAIN-"));
                // ADR-103 amendment 1a: whether the person agrees with how Helix describes the audience the pain names.
                case "CONFIRM_PERSONA" -> new Reveal("PERSONA", null, first("PSN-"));
                // ADR-012 amendment 1: why the person says the experience should work this way — none of the kinds
                // above: not a facet of it, not evidence for a vision statement, not the answer between two answers.
                case "EXPLAIN_REASONING" -> new Reveal("REASONING", null, first("EXP-"));
                // ADR-100 part A: what the expert says of the pain Helix challenged — revised in their words, or
                // reaffirmed with their reason; the code is what Helix offered (CHALLENGE, ALTERNATIVE, EXPERIMENT).
                case "INVESTIGATE" -> new Reveal("PAIN", mark, first("PAIN-"));
                default -> null;
            };
        }

        /**
         * What is already on the record about it, by reference and never as text (ADR-094): the confirmed kinds of
         * record among the move's refs, so the agent does not ask for what ISC already holds.
         */
        @JsonProperty("known")
        public List<String> known() {
            var reveal = reveal();
            return refs.stream()
                    .filter(r -> r.startsWith("KN-") || r.startsWith("PAIN-") || r.startsWith("EXP-")
                            || r.startsWith("TXP-") || r.startsWith("PSN-") || r.startsWith("SVC-"))
                    .filter(r -> reveal == null || !r.equals(reveal.ref()))
                    .toList();
        }

        private String first(String prefix) {
            return refs.stream().filter(r -> r.startsWith(prefix)).findFirst().orElse(null);
        }
    }

    /**
     * One thing that made a move part of the agenda (audit backlog item 6, 3 November 2026).
     *
     * @param kind     ENRICHMENT (an ENR- Helix answered), SUGGESTION (a SUG-), EVENT (an event on the session's log,
     *                 {@code ref} its type and {@code sequence} its sequence — or one of the conversation's turns,
     *                 {@code ref} its turnRef and no sequence), RECORD (a governed record the move was built from:
     *                 PAIN-, KN-, EXP-…), CARRIED (unchanged from the agenda recorded at {@code sequence}), or RULE
     *                 (EdrakQi's own rule, {@code ref} its name, when nothing outside the agenda caused the move)
     * @param ref      the object, the event's type, the turn's ref or the rule's name; null for CARRIED
     * @param sequence the session log's sequence, for an EVENT on the log and for CARRIED
     * @param at       when it happened (an enrichment answered, a suggestion filed, an event written, a turn spoken),
     *                 ISO-8601, where the record says
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Cause(String kind, @JsonProperty(required = false) String ref,
                        @JsonProperty(required = false) Long sequence, @JsonProperty(required = false) String at) {

        /** The most causes one move carries. */
        public static final int MOST = 5;

        public static final String ENRICHMENT = "ENRICHMENT";
        public static final String SUGGESTION = "SUGGESTION";
        public static final String EVENT = "EVENT";
        public static final String RECORD = "RECORD";
        public static final String CARRIED = "CARRIED";
        public static final String RULE = "RULE";

        static Cause carried(long sequence) {
            return new Cause(CARRIED, null, sequence, null);
        }

        static Cause rule(String name) {
            return new Cause(RULE, name, null, null);
        }
    }

    /** What a move asks the agent to reveal: the kind of part, its code where it has one, the record it is about. */
    public record Reveal(String kind, @JsonProperty(required = false) String code,
                         @JsonProperty(required = false) String ref) {
    }

    /**
     * One required argument the hand-back leaves to the agent.
     *
     * @param field the tool's parameter, by its name
     * @param from  what to fill it from: the person's words, verbatim; a choice the person makes; the agent's own id
     */
    public record ToFill(String field, String from) {
    }
}
