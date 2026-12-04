package com.isc.edrak.session.intervention;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Which interventions ask for an acknowledgement (ADR-066). By kind, not by
 * priority.
 *
 * <p>Until ADR-066 an intervention asked for an acknowledgement whenever its
 * priority was not INFO. Priority says how soon something matters; it does not
 * say whether its meaning is lost if the agent never reads it. On
 * SES-00000660 a CONFIRMATION_REQUIRED notice — ELCP-001 §5.4: "say who
 * decides and where; do not wait on it" — was ACTION priority, so it held the
 * session's replay cursor for five days and 240 resumes. On production 7,197
 * interventions sat requires_ack and unacknowledged.
 *
 * <p>An intervention asks for an acknowledgement only when its acknowledgement
 * <em>does</em> something, or when not having read it changes what the agent
 * may do or rely on. Everything else is deliverable once: it is on the
 * session's log, it is delivered live and replayed after the agent's own
 * cursor, and it never holds the cursor.
 *
 * <p>The table is the one place this is decided; ELCP-001 §5.4 and ADR-066
 * carry it in words. A type not in the table is deliverable once. A
 * BLOCKING intervention always asks, whatever its type, because the session
 * itself waits on it (INTERVENTION_PENDING, ARP-001 §5.1).
 */
public final class AcknowledgementPolicy {

    /** Types whose acknowledgement is required, and why. */
    public static final Map<String, String> REQUIRES_ACK;
    /** Types that are deliverable once, and why (documentation; absence means the same). */
    public static final Map<String, String> DELIVERABLE_ONCE;

    static {
        var ack = new LinkedHashMap<String, String>();
        ack.put("BUILD_REQUEST", "the acknowledgement is the hand-off receipt: it marks the BLD ACKNOWLEDGED by the builder (ECD-001 §4)");
        ack.put("OPPORTUNITY_OFFERED", "the acknowledgement moves the opportunity to ACKNOWLEDGED by Labeeb (BAIP-001 §12A, ADR-057)");
        ack.put("SUPERSESSION_IMPACT", "a belief the agent recalled or cited was superseded or archived; unread, the agent keeps relying on it");
        ack.put("CONTRADICTION", "a belief the agent recalled is party to an open contradiction; unread, the agent treats it as settled");
        ack.put("OFFER", "the acknowledgement is the party's receipt of the round EdrakQi put to it; it is recorded on the "
                + "negotiation's notice (fix 4, ADR-074)");
        REQUIRES_ACK = Map.copyOf(ack);

        var once = new LinkedHashMap<String, String>();
        once.put("BUILD_WITHDRAWN", "a notice that a build request was withdrawn; its BUILD_REQUEST is closed with it, so nothing waits on the builder");
        once.put("CONFIRMATION_REQUIRED", "a notice that a proposal waits for its authority; ELCP-001 §5.4: do not wait on it");
        once.put("AUTHORITY_REQUIRED", "the refused act was already refused to the caller synchronously; this says who decides");
        once.put("ACQUISITION_REQUEST", "the request stands on the acquisition register and is re-delivered on open (deliverStandingTo); the cursor is not its memory. "
                + "The insistence relay's form (fix 3: a pain brought in an experience) names facets that stand MISSING on the experience's readiness, which is their memory; "
                + "its vision form (vision statements §6) names a confirmed vision statement nothing confirmed addresses, and the gate's check C-3 is its memory");
        once.put("PAIN_WEIGHED", "an outside agent's view of a pain the session brought, at 0.5; it stands on the pain's weighings and nothing waits on it");
        once.put("PAIN_CONFIRMED", "a pain the session brought or heard was confirmed, or ruled core; it stands on the pain's confirmation and core ruling, and nothing waits on it (owner, 30 Nov 2026)");
        once.put("PAIN_NOT_WEIGHED", "the outside agent did not weigh a pain the session brought; it stands on the pain's failed weighing, EdrakQi asks again on its own, and nothing waits on it (23 Nov 2026)");
        once.put("COUNTER_OFFER", "the other party's counter, relayed; it stands on the negotiation's rounds, and the revised "
                + "offer that follows asks (fix 4, ADR-074)");
        once.put("AGREEMENT", "every party agreed a round and what EdrakQi proposed from it; it stands on the negotiation, "
                + "and a person decides the experience version (fix 4, ADR-074)");
        once.put("DECISION_REQUEST", "EdrakQi asks a negotiation's party to record the decision explain-preserve-trust "
                + "demands and the decided facets the draft lacks; the negotiation and the experience's readiness are "
                + "its memory, a person confirms what comes back, and nothing waits on it (19 Oct 2026)");
        once.put("SUGGESTED_PROBE", "guidance: Helix's open suggestions for the conversation's area, to ask about openly; "
                + "they stand on the suggestion register, in the session package and edrak.recall_suggestions, and nothing waits on it");
        once.put("AREA_MISFIT", "EdrakQi's reading that an area the agent declared does not cover what the conversation "
                + "states; the session's log is its memory, it holds that area's suggestions back from the "
                + "conversation, and nothing waits on it (owner, 7 Nov 2026)");
        once.put("EXPERT_PAIN_NEARBY", "a pain domain experts brought (via Nawaar) close to a customer's problem, offered "
                + "as a question; it stands on the pain list (edrak.recall_pains), the session's log is the memory of "
                + "what was offered, and nothing waits on it (owner, 22 Oct 2026; ADR-077)");
        once.put("UNRECORDED_WORDS", "EdrakQi asks the agent to propose what a person said and nobody proposed, with "
                + "the person's words; the words stand in the session's turns, the session's log is the memory of "
                + "what was asked, and nothing waits on it (owner, 19 Oct 2026)");
        once.put("PAIN_REVELATION_REQUEST", "EdrakQi asks the agent that reported a run that failed the customer to "
                + "reveal the pain behind it (ADR-106); the request stands on its register (PRR-) and in record_episode's "
                + "answer, it lapses unanswered after 14 days, and nothing waits on it");
        once.put("RELEVANT_KNOWLEDGE", "context about a belief (expiring, volatile); useful, and nothing is lost if read late");
        once.put("CONSTITUTION_CONCERN", "the critic's finding stands on the proposal and on the review queue, where it is worked");
        once.put("KNOWLEDGE_GAP", "information: ISC cannot answer this");
        once.put("PREVIOUS_EXPERIENCE", "information: ISC has tried something like this");
        once.put("RELATIONSHIP_DISCOVERY", "information: a proposed relationship touches an object this session touched");
        once.put("AMBIGUITY", "Phase 2 (semantic); information");
        once.put("CAPABILITY_OPPORTUNITY", "Phase 3; information");
        DELIVERABLE_ONCE = Map.copyOf(once);
    }

    private AcknowledgementPolicy() {
    }

    /** Whether an intervention of this type and priority asks the agent to acknowledge it. */
    public static boolean requiresAck(String type, String priority) {
        if (InterventionService.BLOCKING.equals(priority)) {
            return true;
        }
        return type != null && REQUIRES_ACK.containsKey(type);
    }

    public static boolean requiresAck(Intervention intervention) {
        return requiresAck(intervention.type(), intervention.priority());
    }
}
