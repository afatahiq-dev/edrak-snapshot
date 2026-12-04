package com.isc.edrak.review;

import java.util.List;
import java.util.Map;

/**
 * How an experience is manufactured, as one state machine with the agents that move it (owner, 23 October 2026:
 * "How EdrakQi works" did not show Helix, Nawaar and Labeeb). Two machines, joined: the pain's (demand) and the
 * experience's ({@link ExperienceLifecycle}, whose codes the board and the review read and which stay as they are).
 *
 * <pre>
 *  the pain:   HEARD ──propose──▶ MATCHED | NEW ──weigh (NEW)──▶ WEIGHED ──confirm──▶ CONFIRMED
 *              (Nawaar's expert,   (EdrakQi: against         (Helix, 0.5)        (the area's
 *               Labeeb's customer,  the experts' list;                            authority)
 *               a person)           a customer may CORROBORATE)
 *                                                                                     │ an experience to remove it
 *                                                                                     ▼
 *  the experience:  REVEALED ─▶ PROPOSED ─▶ CONFIRMED ─▶ READY ─▶ HANDED_OVER ─▶ BUILDING ─▶ RUNNING ─▶ LEARNING ─┐
 *                      ▲                                                                                          │
 *                      └──────────────────────────── a new version ──────────────────────────────────────────────┘
 *
 *  the build (ADR-089):  ISSUED ─ack─▶ BUILDING ─report BUILT, with evidence─▶ BUILT ─a person accepts─▶ LIVE ─▶ OUTCOME
 *                                       (Labeeb)        (Labeeb)                       (the area's authority)   (proposed by
 *                                                                                                                the agent, confirmed
 *                                                                                                                by a person)
 * </pre>
 *
 * Every state is read from the record; every transition is an act, and the line says whose. Agents propose; a pain
 * is confirmed by a person with authority over its area, or on Helix's weighing (real and core) under the owner's
 * delegation (ADR-103 amendments 1 and 2), recorded so the two never read alike; ISC's capability owners confirm only
 * their capabilities; Labeeb builds.
 */
public final class ManufacturingLine {

    /** One taking part: who, what kind of party, and what they do on the line. */
    public record Agent(String code, String name, String kind, String role, String never) {
    }

    /** What one agent does while the experience (or the pain) is in a state. */
    public record Part(String agent, String does) {
    }

    /** One state of the pain, before an experience removes it. */
    public record PainState(String code, int order, String title, String means, String actor, String moves, String where,
                            List<Part> parts) {
    }

    /** One experience state with the agents' parts in it: the lifecycle's own state, unchanged, and who does what. */
    public record Step(ExperienceLifecycle.State state, List<Part> parts) {
    }

    /**
     * One state of the build after the hand-off (ADR-089): the build request's own state on the record, whose act
     * moves it on, and where. Read beside the experience's HANDED_OVER and BUILDING, which it details.
     */
    public record BuildState(String code, int order, String title, String means, String actor, String moves, String where,
                             List<Part> parts) {
    }

    /** The whole line: who takes part, the pain's machine, the experience's, its exits, and the build's states. */
    public record Line(List<Agent> agents, List<PainState> pain, List<Step> experience, List<ExperienceLifecycle.State> exits,
                       String join, String loop, List<BuildState> build) {
    }

    /** After the hand-off: the build request from issued to the outcome on the pain (ADR-089). */
    public static final List<BuildState> BUILD = List.of(
            new BuildState("ISSUED", 1, "Handed over", "A build request (BLD-) carries the blueprint as it stood; Labeeb "
                    + "hears it in every relationship it opens until it acknowledges.", "the person, or EdrakQi after its gate",
                    "Labeeb acknowledges the BUILD_REQUEST intervention.", "Experience review · Labeeb's session",
                    List.of(new Part("PEOPLE", "a person with authority over the area hands it over; or EdrakQi, once its "
                                    + "constitutional gate passed and a customer took the opportunity up"),
                            new Part("LABEEB", "takes the opportunity up with its customer's words (edrak.take_up_opportunity)"))),
            new BuildState("BUILDING", 2, "Building", "Labeeb acknowledged and reports it is building the app or mini-app "
                    + "from the blueprint.", "Labeeb", "Labeeb reports BUILT with the evidence (edrak.report_build).",
                    "Labeeb · MCP", List.of(new Part("LABEEB", "builds every step on ISC's capabilities, and closes only the capability gaps "
                    + "routed to the builder (BUILDER_BUILDS)"),
                    new Part("PEOPLE", "the owning function of ISC closes every other gap (ISC_BUILDS, ISC_ACQUIRES) "
                    + "and resolves it; the build goes LIVE only once they are resolved"))),
            new BuildState("BUILT", 3, "Delivered", "Labeeb delivered it, with evidence: where it runs (a URL or the app "
                    + "id), the version, and what was built for every step. The opportunity resting on it is BUILT.",
                    "Labeeb", "A person at ISC accepts it into service.", "What needs you · the build request",
                    List.of(new Part("LABEEB", "reports where it runs and what each step became"),
                            new Part("PEOPLE", "read the evidence and try it"))),
            new BuildState("LIVE", 4, "Live", "A person with authority over the area accepted it into service. Its runs "
                    + "are recorded as episodes of this build.", "the area's authority",
                    "The people who use it say whether it relieved their pain.", "Experience review",
                    List.of(new Part("PEOPLE", "accept it; never an agent"),
                            new Part("LABEEB", "records each run (edrak.record_episode with buildRef)"))),
            new BuildState("OUTCOME", 5, "Did it relieve the pain?", "Per pain the experience removes: relieved, partly or "
                    + "not, in the people's words, with who said it by their part. Confirmed, it is kept on the pain and "
                    + "told to Helix without the people's words.", "the agent proposes; the area's authority confirms",
                    "A new version of the experience starts from what was learned.", "What needs you · Pains",
                    List.of(new Part("LABEEB", "proposes the outcome from its own sessions (edrak.propose_build_outcome)"),
                            new Part("PEOPLE", "confirm or reject it"),
                            new Part("HELIX", "is told the confirmed outcome, to learn what removes the pain"))));

    public static final List<Agent> AGENTS = List.of(
            new Agent("EDRAKQI", "EdrakQi", "the cognitive system",
                    "Drives every conversation toward the pain and the experience that removes it: grounds on the record, matches "
                            + "a pain against the experts' list, asks Helix in the background, says the next move, reveals, verifies "
                            + "every facet and the Constitution, and keeps the record of who did what.",
                    "never signs: it orchestrates — proposes, verifies and keeps apart who validated what"),
            new Agent("NAWAAR", "Nawaar", "business agent — the domain experts' side",
                    "Interviews domain experts and has them break their domain into experiences, services and transaction "
                            + "patterns (the real value), and name the pains those experiences carry, in their own words. "
                            + "Those pains are the list every customer's pain is matched against.",
                    "never confirms a pain itself; brings experts' words, not customers'; may confirm a persona Helix suggested once the expert agrees"),
            new Agent("LABEEB", "Labeeb", "enterprise agent — the customers' side, and the builder",
                    "Faces the people who meet a pain in an experience and want it solved: dives with them to fulfil the "
                            + "experience's facets and brings their pain and the solution they propose. EdrakQi offers it the experts' "
                            + "pains near the customer's topic to ask about, and the customer may corroborate one. It builds "
                            + "the confirmed experience on capabilities their ISC owners confirmed.",
                    "never confirms a pain or a capability; a customer's words reach the record only through it, verbatim; may confirm a persona Helix suggested once the customer agrees"),
            new Agent("HELIX", "Helix", "external advisor, weighed at 0.5",
                    "Weighs a pain that is not on the list — is it real, is it core, how important — and brings the "
                            + "experiences designed around the world to remove that pain, with their knowledge and transaction "
                            + "patterns. They are kept as suggestions (SUG-…) and referenced later, when the experience is "
                            + "designed with the customer: what the person takes from one cites it as inspiredBy. Asked again "
                            + "when the conversation moves to a new topic. For a confirmed experience it drafts what is "
                            + "missing, and the area's expert accepts, corrects or rejects each draft (ADR-093).",
                    "never confirms anything but this: its weighing, real and core, of a pain Labeeb or Nawaar brought stands as the "
                            + "pain's confirmation by the owner's delegation, recorded as HELIX_WEIGHT, never as a person's; "
                            + "it never asserts an ISC capability; everything else it gives is a suggestion the person accepts or declines"),
            new Agent("PEOPLE", "ISC's people", "the functions that sign",
                    "The person in the conversation records what they affirm. The Knowledge Office recognises a new area and "
                            + "may confirm in every area; each area's authority confirms its pains and experiences and hands a "
                            + "ready experience to the builder. Each ISC capability owner confirms only their own capability. The area's expert, named by its authority, rules on Helix's "
                            + "drafts of what a confirmed experience is missing (ADR-093).",
                    "—"));

    public static final List<PainState> PAIN = List.of(
            new PainState("HEARD", 1, "Heard", "A pain said in someone's own words, in a conversation: an expert to Nawaar, a "
                    + "customer to Labeeb, a person on the console. Nothing is on the record yet.",
                    "Nawaar · Labeeb · the person",
                    "The agent brings it with the speaker's words verbatim (edrak.propose_pain, or console_record_pain), under a recognised area.",
                    "Talk with EdrakQi · the agents' sessions",
                    List.of(new Part("NAWAAR", "hears the experts' pains as they break their domain into experiences and services"),
                            new Part("LABEEB", "hears the customer's pain and what they would do about it"),
                            new Part("EDRAKQI", "names the words not yet recorded, and asks for them to be proposed"),
                            new Part("PEOPLE", "the Knowledge Office recognises the area first, when the pain fits none"))),
            new PainState("ON_THE_LIST", 2, "Matched or new", "EdrakQi matched the words against the pains already on the "
                    + "list, the experts' among them. MATCHED: no new pain, the words stand as testimony on it. CORROBORATED: a "
                    + "customer recognised an expert's pain. NEW: proposed as a new pain.",
                    "EdrakQi",
                    "A NEW pain is offered to Helix to weigh; a matched one gains a witness.",
                    "Pains · the conversation's verdict",
                    List.of(new Part("EDRAKQI", "matches, records the observation, and tells the speaker the verdict in one sentence"),
                            new Part("LABEEB", "may bring corroborates: PAIN-… when its customer recognises an expert's pain"),
                            new Part("NAWAAR", "its experts' pains are the list a customer's pain is matched against"))),
            new PainState("WEIGHED", 3, "Weighed by Helix", "Helix's outside view of a new pain: real or not, core or not, "
                    + "and how important. Real and core, on a pain Labeeb or Nawaar brought, it confirms the pain by the owner's "
                    + "delegation (HELIX_WEIGHT); otherwise it stays a suggestion at 0.5.",
                    "Helix",
                    "Confirmed on Helix's weighing, or by the area's authority, with the weighing in front of them.",
                    "What needs you · Pains",
                    List.of(new Part("HELIX", "weighs the pain within its own hourly allowance, and brings the experiences designed worldwide to remove it"),
                            new Part("EDRAKQI", "keeps those experiences as suggestions, and carries the weighing to the pain's page and to Labeeb's next recall"))),
            new PainState("CONFIRMED", 4, "Confirmed pain", "A person with authority over the area signed it, or Helix's weighing confirmed it by "
                    + "delegation: this is a pain ISC knows people meet. Which of the two is on the record.",
                    "the area's authority, or Helix's weighing",
                    "An experience that removes it is revealed in a conversation and the pain is related to it (FELT_IN).",
                    "What needs you",
                    List.of(new Part("PEOPLE", "the area's authority confirms; the Knowledge Office may confirm in every area"),
                            new Part("HELIX", "its weighing, real and core, confirms a pain Labeeb or Nawaar brought (HELIX_WEIGHT)"),
                            new Part("EDRAKQI", "offers confirmed experts' pains to Labeeb when a customer's topic comes close"))));

    /** What each agent does in each experience state, by the lifecycle's code. */
    static final Map<String, List<Part>> PARTS = Map.of(
            "REVEALED", List.of(
                    new Part("EDRAKQI", "composes the experience from the person's words and the record, and puts Helix's worldwide experiences for the pain in front of them to ask about"),
                    new Part("LABEEB", "is asked which capabilities could assemble it; what it does not know is a declared gap"),
                    new Part("HELIX", "its experiences that remove the pain elsewhere are referenced while the experience is designed with the customer; what the customer takes from one cites it as inspiredBy"),
                    new Part("PEOPLE", "the person presses Record on the card once the area is recognised")),
            "PROPOSED", List.of(
                    new Part("EDRAKQI", "walks the facets: the pain related, the outcome and its metric, whom it serves, the capabilities, the principles"),
                    new Part("NAWAAR", "its experts supply the services and transaction patterns of the domain the experience sits in"),
                    new Part("LABEEB", "brings the customers' words that fill the facets, and their pains; asks them about Helix's experiences and records which they recognise"),
                    new Part("HELIX", "asked again when the conversation moves to a new topic; its suggestions stay referenced, never evidence"),
                    new Part("PEOPLE", "the area's authority confirms it under What needs you")),
            "CONFIRMED", List.of(
                    new Part("EDRAKQI", "its manufacturing engine (ADR-093) names every blocker and whom it waits on, on the Manufacturing desk; drafts the journey from the confirmed transaction pattern, files the declared gaps and suggests who owns each; checks the assembly against the Constitution and every facet against something confirmed"),
                    new Part("HELIX", "drafts the facets, the outcome metric and the principles nothing on the record fills (FACET_DRAFT), within its hourly allowance; its suggestions already on the record are put to use first"),
                    new Part("LABEEB", "where it holds a conversation in the area, is told what the experience is missing and asks its customers; the expert never waits on it"),
                    new Part("NAWAAR", "brings the transaction pattern with the experts when none is confirmed"),
                    new Part("PEOPLE", "the area's expert accepts, corrects or rejects each draft on the console — their own act, confirmed in the same act where they may validate; a person confirms the journey and its decision, and owns each gap")),
            "READY", List.of(
                    new Part("EDRAKQI", "its verification passes beside the business approval: both gates; the engine runs the critic and asks the constitutional gate"),
                    new Part("PEOPLE", "a person with authority over the area hands it to Labeeb")),
            "HANDED_OVER", List.of(
                    new Part("LABEEB", "hears the build request in every relationship it opens until it acknowledges")),
            "BUILDING", List.of(
                    new Part("LABEEB", "builds the app or mini-app from the blueprint on ISC's capabilities, and closes only the capability gaps routed to the builder (BUILDER_BUILDS); reports BUILDING, then BUILT with where it runs and what each step became"),
                    new Part("PEOPLE", "the function that owns each other gap builds or acquires it for ISC, and resolves it with the capability ISC now provides (ADR-086); a person accepts the delivered build into service (LIVE)")),
            "RUNNING", List.of(
                    new Part("LABEEB", "and the capability agents record each run as an episode of the live build"),
                    new Part("PEOPLE", "confirm whether it relieved the pain, from the people's words Labeeb brings")),
            "LEARNING", List.of(
                    new Part("EDRAKQI", "proposes what the runs taught"),
                    new Part("PEOPLE", "confirm the learning; a new version starts the machine again at Proposed")));

    public static Line line() {
        var main = ExperienceLifecycle.STATES.stream().filter(s -> s.order() <= 8)
                .map(s -> new Step(s, PARTS.getOrDefault(s.code(), List.of()))).toList();
        var exits = ExperienceLifecycle.STATES.stream().filter(s -> s.order() > 8).toList();
        return new Line(AGENTS, PAIN, main, exits,
                "A confirmed pain is where an experience begins: one is revealed to remove it, and the pain is related to it.",
                "A new version of a confirmed experience starts the machine again at Proposed.", BUILD);
    }

    private ManufacturingLine() {
    }
}
