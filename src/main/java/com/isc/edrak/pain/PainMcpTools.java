package com.isc.edrak.pain;

import com.isc.edrak.acquisition.FacetInsistence;
import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.expertpain.ExpertPains;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The pain list over MCP (ADR-069): Labeeb brings the pain a person met in an
 * experience and learns whether it is on Nawaar's list; Nawaar, and anyone
 * building, reads the list. A thin adapter: the rule is {@link PainIntake}'s,
 * every write the {@link PainRegister}'s.
 */
@Component
public class PainMcpTools {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    public static final String TOOL_PROPOSE_PAIN = "edrak.propose_pain";
    public static final String TOOL_RECALL_PAINS = "edrak.recall_pains";

    private static final Logger log = LoggerFactory.getLogger(PainMcpTools.class);

    private final PainIntake intake;
    private final CallerIdentityResolver callerResolver;
    /** EdrakQi's insistence on the experience's missing facets (fix 3); absent, the answer is the intake's alone. */
    private final ObjectProvider<FacetInsistence> insistence;

    /** The experts' pains near the one filed, for a customer conversation (ADR-077); absent, none are named. */
    private final ObjectProvider<ExpertPains> expertPains;

    public PainMcpTools(PainIntake intake, CallerIdentityResolver callerResolver,
                        ObjectProvider<FacetInsistence> insistence, ObjectProvider<ExpertPains> expertPains) {
        this.intake = intake;
        this.callerResolver = callerResolver;
        this.insistence = insistence;
        this.expertPains = expertPains;
    }

    @McpTool(name = TOOL_PROPOSE_PAIN,
            description = """
                    Bring a pain a person told you, in their own words, and learn whether it is on Nawaar's pain \
                    list — the pains on the record in that area, CONFIRMED first then PROPOSED (never a pain an \
                    outside agent proposed and nobody has said). For \
                    Labeeb, with the people who met a pain in an experience; Nawaar may bring an expert's the same \
                    way. The statement and every quote must be found word for word (at least three words) in a \
                    person's turn of your own session: sync the turn first, never paraphrase or translate.
                    \
                    The answer is the closest pains on the list with their similarity and a verdict. MATCHED: the \
                    pain is already held; no new pain is created, the person's words are recorded as testimony on \
                    it. NOT_ON_LIST: it is proposed as a new pain, PROPOSED, and weighByExternalAgent is true — an \
                    external advisor is asked how important, real and core it is, as a suggestion. Either way, \
                    naming the experience proposes where it was met (FELT_IN, FELT_LEAVING, FELT_ENTERING), and next \
                    names the experience's facets that have nothing on the record behind them: dive with the person \
                    on those (EdrakQi also says so once in the session, as an ACQUISITION_REQUEST). A NOT_ON_LIST \
                    pain's weighing arrives later in the same session as PAIN_WEIGHED: an outside agent's view at \
                    0.5, never ISC's knowledge. If the outside agent does not weigh it, PAIN_NOT_WEIGHED says so and \
                    why; the pain stays PROPOSED and EdrakQi asks again on its own. A correction (supersedes) is \
                    weighed again as the pain's new wording. An expert's pain (a business agent's relationship) is not weighed \
                    when proposed: only once a person confirms it, as its statement alone (EOC-001 art. 11). A \
                    proposal is not truth: a person with authority over the area confirms it, never you.
                    \
                    In a customer conversation, expertPainsNearby names up to three pains domain experts brought \
                    (via Nawaar) close to this one, with Helix's weighing: ask whether the person also meets each, \
                    in their own words, never as theirs. If the customer confirms in their own words, file it with \
                    corroborates=PAIN-… (that pain), their words as the statement: the verdict is CORROBORATED and \
                    the words stand on the experts' pain, with no new pain and nothing weighed again. The words are \
                    checked exactly as always. corroborates is accepted only for a pain EdrakQi offered this \
                    conversation (in expertPainsNearby or as the EXPERT_PAIN_PROBE move), still alive and readable, \
                    in a customer conversation (ENTERPRISE_AGENT or HUMAN_MEDIATED_AGENT), with words sharing at \
                    least a little with its statement; otherwise it is refused with the reason, and you bring the \
                    words without it.
                    \
                    When the person's words answer one of Helix's suggestions (edrak.recall_suggestions), send its \
                    SUG- reference as inspiredBy: the suggestion gains this person's affirmation and the pain stays \
                    theirs. The person must have said it in their own words — their words equal to the suggestion's \
                    own sentence are refused. resembles names open suggestions the words overlap, as a hint.
                    \
                    When the person corrected a pain of yours still waiting ("not every week, every month"), bring \
                    their corrected words as the statement with supersedes {ref: PAIN-…, version, sourceQuotes}, \
                    quoting them taking the old words back: the pending wording is withdrawn and this becomes the \
                    same pain's next wording (verdict SUPERSEDED), both or neither, under the rules of \
                    edrak.withdraw_proposal.
                    \
                    ADR-106: when EdrakQi asked you to reveal the pain behind a run that failed the customer (a \
                    PRR- request, from edrak.record_episode or as PAIN_REVELATION_REQUEST), answer it here with \
                    answersRequest and evidence instead of sessionId: EdrakQi needs no transcript. The statement \
                    must be one of the person's quotes in evidence; the experience is the request's; the pain is \
                    weighed by Helix as any agent's pain, and the request is ANSWERED.""")
    public PainIntake.Intake proposePain(
            @McpToolParam(description = "The session id edrak.relationship_open gave you: the session the person said "
                    + "it in. Their words are checked against its turns. Required unless you answer a request "
                    + "(answersRequest).", required = false)
            String sessionId,
            @McpToolParam(description = "The pain in the person's own words, verbatim from a turn of that session, in "
                    + "the language they spoke.", required = true)
            String statement,
            @McpToolParam(description = "BCP-47 tag of the statement: ar, en, ar-IQ.", required = true)
            String language,
            @McpToolParam(description = "The governed area (domain code) the pain belongs to: the area your relationship acts in. Its "
                    + "confirmer decides the pain. Refused when it is not a governed area, when your relationship "
                    + "acts in one other area, or when the experience named is in none of it; a pain not on the list "
                    + "names, in closeInOtherAreas, close pains of other areas.", required = true)
            String domain,
            @McpToolParam(description = "More of the person's words about the pain, each verbatim from a turn of the "
                    + "session. The statement is cited either way.", required = false)
            List<String> quotes,
            @McpToolParam(description = "The experience the pain was met in, by code or EXP- id. Optional.",
                    required = false)
            String experienceRef,
            @McpToolParam(description = "Where in the experience: FELT_IN (inside it, the default when an experience "
                    + "is named), FELT_LEAVING (as they leave it) or FELT_ENTERING (as they enter it).",
                    required = false)
            String relation,
            @McpToolParam(description = "Who feels it, in the person's description. Optional.", required = false)
            String feltBy,
            @McpToolParam(description = "Governed persona codes who feel it. Optional; an unknown code is refused.",
                    required = false)
            List<String> personas,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED. Defaults to INTERNAL.",
                    required = false)
            Classification classification,
            @McpToolParam(description = "The Helix suggestion (SUG- reference) the person's words answer, when "
                    + "you asked about one openly and they told you in their own words. Optional.", required = false)
            String inspiredBy,
            @McpToolParam(description = "The pain domain experts brought (PAIN- reference) that EdrakQi offered this "
                    + "conversation, when the customer confirms in their own words that they meet it. Their words "
                    + "(statement, quotes) are still required and checked; this only names the pain they speak to. "
                    + "Optional.", required = false)
            String corroborates,
            @McpToolParam(description = "The person corrected a pending pain of yours: {ref, version, sourceQuotes} "
                    + "— the PAIN- and the version they corrected, and their words doing so, verbatim, from turns of "
                    + "this session synced after it. The statement becomes that pain's next wording. Optional.",
                    required = false)
            com.isc.edrak.withdrawal.Supersedes supersedes,
            @McpToolParam(description = "Pains (PAIN- references) the person's words are NOT, though their wording "
                    + "is close: say so when the person describes a different pain from one EdrakQi would match it "
                    + "to. The words are then not matched to those pains, and are brought as a new pain if no other "
                    + "is close enough. Optional.", required = false)
            List<String> distinctFrom,
            @McpToolParam(description = "ADR-106: the PRR- request you answer, when EdrakQi asked you to reveal the "
                    + "pain behind a run that failed the customer. Then send evidence, and sessionId is not needed.",
                    required = false)
            String answersRequest,
            @McpToolParam(description = "ADR-106, with answersRequest: the person's words as you hold them, each "
                    + "{quote, turnRef (your own id of the turn), saidAt (ISO-8601, optional), turnSha256 (sha256 hex "
                    + "of the whole turn as you hold it, so an audit can check it)}. The statement is one of the "
                    + "quotes.", required = false)
            List<com.isc.edrak.pain.revelation.PainRevelations.Quote> evidence) {

        if (answersRequest != null && !answersRequest.isBlank()) {
            return intake.bringRevealed(new PainIntake.BroughtPain(sessionId, statement, language, domain, quotes,
                    experienceRef, relation, feltBy, personas, classification, inspiredBy, corroborates, supersedes,
                    distinctFrom == null ? List.of() : distinctFrom), answersRequest, evidence, callerResolver.current());
        }
        if (evidence != null && !evidence.isEmpty()) {
            throw new IllegalArgumentException("evidence answers a request: send answersRequest with it, or bring the "
                    + "words from your session as statement and quotes.");
        }
        return com.isc.edrak.session.OriginSession.in(sessionId,
                () -> propose(new PainIntake.BroughtPain(sessionId, statement, language, domain, quotes,
                        experienceRef, relation, feltBy, personas, classification, inspiredBy, corroborates,
                        supersedes, distinctFrom == null ? List.of() : distinctFrom), callerResolver.current()));
    }

    /**
     * The intake's answer, and — when the pain was placed in an experience —
     * EdrakQi's insistence on that experience's missing facets, appended to
     * {@code next} as a delegation and raised once into the session
     * ({@link FacetInsistence}). After the intake's transaction has committed:
     * the pain stands whatever the insistence does, and reading the facets
     * never fails the call that brought it.
     */
    PainIntake.Intake propose(PainIntake.BroughtPain brought, CallerIdentity caller) {
        // ADR-106 stage 1: for an agent whose conversation EdrakQi does not read, EdrakQi does not direct it either —
        // no experts' pains to probe, no facets to insist on. The pain is filed and weighed as ever.
        if (reading != null && reading.offForAgent(caller.agentId())) {
            return intake.bring(brought, caller);
        }
        var answer = nearby(intake.bring(brought, caller), brought);
        var relay = insistence.getIfAvailable();
        if (relay == null || brought.experienceRef() == null || brought.experienceRef().isBlank()) {
            return answer;
        }
        try {
            var insisted = relay.insist(brought.sessionId().strip(), brought.experienceRef().strip(), caller);
            return insisted == null ? answer : answer.withNext(insisted.delegation());
        } catch (RuntimeException unread) {
            log.warn("{}: the missing facets of {} were not named: {}", answer.pain(), brought.experienceRef(),
                    unread.getMessage());
            return answer;
        }
    }

    /**
     * Moment A of ADR-077: the pains domain experts brought close to the one just filed from a customer conversation,
     * after the intake committed. Reading them never fails the call that brought the pain.
     */
    private PainIntake.Intake nearby(PainIntake.Intake answer, PainIntake.BroughtPain brought) {
        var experts = expertPains.getIfAvailable();
        if (experts == null) {
            return answer;
        }
        try {
            return answer.withExpertPains(experts.nearFiled(brought.sessionId().strip(), brought.statement(),
                    brought.domain(), answer.pain()));
        } catch (RuntimeException unread) {
            log.warn("{}: the experts' pains near it were not read: {}", answer.pain(), unread.getMessage());
            return answer;
        }
    }

    @McpTool(name = TOOL_RECALL_PAINS,
            description = """
                    Read Nawaar's pain list: the pains on the record, CONFIRMED first, then PROPOSED ones awaiting \
                    a person. Helix's own ideas are not on it: edrak.recall_suggestions reads them, as suggestions \
                    to ask about openly. Filter by area, by \
                    the experience a pain is met in, and by words (lexical overlap with the statement; pains are \
                    never searched semantically). Each comes with its PAIN- id, statement in the person's words, \
                    state and origin, observedBy: how many distinct people an agent brought it from, and helix: \
                    Helix's weighing when it weighed it (importance, real, core, reportedWorldwide, similar pains, \
                    where seen), an outside agent's view at 0.5. Read it \
                    before asking a person for a pain, and offer the ones that fit; a PROPOSED pain is not yet true.""")
    public PainIntake.PainList recallPains(
            @McpToolParam(description = "The governed area (domain code). Omit for every area.", required = false)
            String domain,
            @McpToolParam(description = "Only pains met in this experience (code or EXP- id).", required = false)
            String experienceRef,
            @McpToolParam(description = "Words the statement should share. Omit for the whole list.",
                    required = false)
            String text,
            @McpToolParam(description = "At most this many; default 20, at most 100.", required = false)
            Integer limit) {

        return intake.recall(domain, experienceRef, text, limit, callerResolver.current());
    }
}
