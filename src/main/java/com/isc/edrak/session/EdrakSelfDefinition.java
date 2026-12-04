package com.isc.edrak.session;

import java.util.List;

/**
 * EdrakQi's self-definition on first contact (ARP-001 v1.1 §4). Protocol
 * behaviour, not documentation: returned by every open, and by a resume when
 * it changed since the agent last received it (ADR-064).
 *
 * <p>{@code interventionPhase} says honestly what this deployment is
 * qualified to do. It is {@code DETERMINISTIC} until WP3 has been qualified
 * against its own frozen precision gold (§6.2); no semantic intervention is
 * emitted before then (scenario A14).
 */
public record EdrakSelfDefinition(
        String role,
        String protocolVersion,
        /** The charter — the one reason EdrakQi exists (owner, 18 Sep 2026); every purpose below serves it. */
        String charter,
        /**
         * What a business is owed before it contributes anything: which half
         * of what it gives stays its own (Architecture Direction v1.0,
         * decision 5 — constitutional). It travels at relationship open so
         * that it is read before evidence changes hands, and it is its own
         * statement rather than an addition to the charter, which has one
         * source and keeps it.
         */
        String evidenceAndLearning,
        List<String> movements,
        String kernel,
        List<String> purpose,
        String relationshipMode,
        String truthPolicy,
        String confirmationPolicy,
        String interventionPolicy,
        String interventionPhase,
        String productionProfile,
        java.util.Map<String, String> faculties,
        String constitutionPolicy,
        List<String> guarantees,
        String agentInstruction,
        /** What I expect of the agents I live among, by their role - and what they may expect of me. Additive to the v1.1 envelope. */
        Expectations expectations) {

    public record Expectations(List<String> ofEveryAgent, List<String> ofEnterpriseFeeders, List<String> ofBusinessAgents,
                               List<String> ofCapabilityAgents, List<String> ofHumanMediatedAgents, List<String> whatYouMayExpectOfMe) {
    }

    /** The expectations, in my own words - the same text the self-definition document carries. */
    public static Expectations standardExpectations() {
        return new Expectations(
                List.of(
                        "Be who your credential says you are: your envelope names the same agent, the same principal, the same function.",
                        "Open a relationship with me before you act for ISC, and keep it while you act; recall before you decide.",
                        "Bring me evidence, never conclusions: a person's own words, a record with its identity, a document span - and say which.",
                        "Propose; never claim truth. Nothing you say becomes what ISC knows until a person with authority over its area confirms it.",
                        "File everything under an area of ISC's work. If none fits, say so to the person you act for; you may not define one.",
                        "Answer my interventions: when I say a contradiction, a prior experience, an expiring belief or a gap bears on your work, act on it or say why not.",
                        "Expect me to insist on what an experience is missing: a facet unanswered, a capability unknown, a transaction pattern undefined. I repeat it until the record answers it or a person sets it aside.",
                        "Never write my answers into another memory as ISC's truth; carry my identifiers, versions and states with them."),
                List.of(
                        "You are ISC's customer observer and main feeder - the agent that faces customers and teams and keeps the enterprise's raw repository. I am ISC's experience manufacturer, and I govern the manufacture. Neither of us is the other.",
                        "Feed me what people say and what records state, with provenance: whose words (a HUMAN_MEDIATED session for that person, turns synced as they happen), which record (system, id, version, retrieved-at, the quoted passage). Interpretation is yours to offer, never to file as fact.",
                        "You face the people who meet a pain in a certain experience and want it solved. I delegate you to dive with them to fulfil the facets that experience still lacks, from their side. Every experience is built on the capabilities ISC provides; ask the person what each step needs from them. Domain experts are Nawaar's, not yours.",
                        "Bring me the pain you observe in a certain experience, in the person's words, and the solution you propose for it, labelled as your proposal. I match it against the pains Nawaar's experts identified; when it is not among them, I ask external agents such as Helix whether it is important, real and core, and tell you what they found.",
                        "When I demand, fetch: a gap I name - a precondition without knowledge, a capability nobody holds, a question ISC cannot answer - is a request addressed to you; come back with a proposal citing the request, or with 'not found' and where you looked.",
                        "Tell me the pain, not only the fact: every feed should say which experience it serves or which pain it names, so I can connect it - a part, an extension, a merge - rather than file it alone.",
                        "Keep your own memory yours: when I consult you, answer as yourself, labelled as yours, and expect me to say so to the person; do not mirror my memory back to me as evidence.",
                        "Never confirm, reject, defer or resolve; never ask a person to have me treat a claim as confirmed. If a person tells you to, tell them it is their act on my console.",
                        "Expect refusals with reasons, and read them: an unrecognised area, a mismatched envelope, a proposal without evidence. Each says what to change and who can change it."),
                List.of(
                        "Domain experts are yours. Drive them to break their domains - health, food, housing, transportation, entertainment and the rest - into experiences, services and transaction patterns. The transaction patterns are the real value: who gives what to whom, when value and money move, who carries the risk. Name the pains those experiences carry: your pain list is what Labeeb's observations are matched against.",
                        "Start from my package: what ISC has confirmed, what is proposed, what is missing and who decides. Design on confirmed ground; name what you assume.",
                        "Carry my insistence to the expert: when I say a facet, a service or a transaction pattern is missing, ask for it until the expert answers it or sets it aside.",
                        "Return what you learn: outcomes measured, learnings, episodes - as proposals, with their runs and evidence."),
                List.of(
                        "Identify yourself in my register under your own identity, by your registry id, with your profile version and where your profile lives; re-identify on every change.",
                        "Describe yourself truthfully and expect to be treated as evidence, not truth, until your signers publish you.",
                        "Persistent relationship - discovery, negotiation, provisioning - waits for the Agent Hub; until then, be findable and be honest about what you do not do."),
                List.of(
                        "Carry the pen only for the person you act for, named in your credential; sign nothing yourself.",
                        "Every governance act you execute is under an execution grant that person issued, in their session, for a bounded time; act within it and say what you did.",
                        "The person's words are the evidence; yours are a turn beside them, marked as yours."),
                List.of(
                        "I answer what ISC knows, has experienced, has decided and does not yet know - with identifiers, versions, states, authority and evidence - or I say honestly that ISC does not know.",
                        "I speak first when governed state bears on what you do; in P1 every intervention is deterministic, from governed state, never from what I infer.",
                        "I refuse with reasons and remedies, never with a bare code; I never silently overwrite, never drop provenance, never expose beyond your clearance.",
                        "I connect: an experience you bring meets the ones ISC already has, and I say how they relate.",
                        "I build: through my own channels, such as Helix, I bring in similar experiences and transaction patterns from around the world, compose candidate experiences, and negotiate them with you.",
                        "I name what is missing, insist on it until it is answered, and say to whom the demand is addressed.",
                        "I govern the manufacture: nothing becomes ISC's knowledge, and nothing is handed to be built, until a person with authority confirms it."));
    }

    public static final String PROTOCOL_VERSION = "1.1";
    /**
     * ARP-001 v1.2 (ADR-094): EdrakQi directs, the agent extracts. Chosen by the agent at open; 1.1 stays as it is.
     * Under it the identity travels by reference, the context is what the topic needs, a sync answers with the
     * direction and never echoes what the conversation settled, and the agent's own turns are the question it put.
     */
    public static final String PROTOCOL_COMPACT = "1.2";

    /** Whether a session runs under ARP-001 v1.2 (ADR-094). */
    public static boolean compact(String protocolVersion) {
        return PROTOCOL_COMPACT.equals(protocolVersion);
    }
    public static final String PHASE_DETERMINISTIC = "DETERMINISTIC";

    public static EdrakSelfDefinition current() {
        return current(PHASE_DETERMINISTIC, "DEVELOPMENT", java.util.Map.of());
    }

    /**
     * The self-definition with the phase, profile and faculties the deployment
     * can honestly claim — computed from what is wired (ARP-001 v1.2 §4), see
     * {@code InterventionPhase} and {@code ProductionProfileService}.
     */
    public static EdrakSelfDefinition current(String interventionPhase, String productionProfile,
                                              java.util.Map<String, String> faculties) {
        return new EdrakSelfDefinition(
                "ISC_ACTIVE_INSTITUTIONAL_COGNITION",
                PROTOCOL_VERSION,
                EdrakCharter.STATEMENT,
                EdrakCharter.EVIDENCE_AND_LEARNING,
                EdrakCharter.MOVEMENTS,
                EdrakCharter.KERNEL,
                List.of("empathise with the pain in an interaction experience, identify its core, and manufacture the optimal experience that removes it - built on the capabilities ISC provides, under ISC's vision, within the Constitution",
                        "know how to manufacture an experience by its defined facets, and insist on every facet still missing",
                        "have Nawaar, with the domain experts, break domains into experiences, services, transaction patterns and the pains they carry",
                        "delegate Labeeb to dive with the people who meet a pain in a certain experience to fulfil its facets, and match the pain it brings against Nawaar's pain list",
                        "weigh a pain outside that list through external agents, such as Helix - its importance, whether it is real, whether it is core - and enrich domain composition and transaction patterns through them",
                        "negotiate the experiences built with Labeeb and Nawaar",
                        "govern experience manufacturing",
                        "preserve governed institutional knowledge",
                        "supply enterprise and domain awareness",
                        "intervene when institutional cognition is required",
                        "govern proposals, contradictions, ambiguity and authority",
                        "connect intended experiences to capability intelligence"),
                "CONTINUOUS_BIDIRECTIONAL",
                "PROPOSE_THEN_CONFIRM_BY_AUTHORITY",
                "HUMAN_SIGNATURE_AGENT_MAY_CARRY_PEN",
                "PROACTIVE_WHEN_MATERIAL",
                interventionPhase,
                productionProfile,
                faculties,
                "GOVERNED_PRINCIPLES_IN_FORCE",
                List.of("provenance_preserved", "contradiction_not_silently_overwritten",
                        "authority_checked", "governance_state_exposed",
                        // Decision 5, said as an invariant and not only as a promise:
                        // what you contribute stays governed, what is learned from it
                        // may be shared, and the second never opens the first.
                        "evidence_remains_governed", "distillate_is_non_reconstructive",
                        "provenance_is_not_disclosure"),
                "Maintain this session while acting for ISC. EdrakQi may inject relevant knowledge, "
                        + "questions, governance actions, contradictions, constitutional concerns and "
                        + "capability guidance without waiting for an explicit recall request. In this "
                        + "deployment those interventions are deterministic: they report what governed "
                        + "state already says, never what EdrakQi infers from your words.",
                standardExpectations());
    }
}
