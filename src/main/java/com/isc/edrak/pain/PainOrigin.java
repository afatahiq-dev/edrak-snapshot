package com.isc.edrak.pain;

/**
 * Where a pain or a pain edge was proposed from (ADR-046 amendment 1).
 *
 * <p>Recorded with an {@code originRef} naming the exact place, so a validator
 * can open the words before deciding: the console chat id for
 * {@link #CONVERSATION}, the agent-conversation session id for
 * {@link #AGENT_CONVERSATION} (Labeeb proposes there; since ADR-069 also over
 * MCP, {@code edrak.propose_pain}, referenced by the relationship session the
 * person's words were synced into and checked against its turns), the
 * review reference for {@link #REVIEW}. {@link #SEED} is the local fixture only
 * and is the one origin that needs no reference. {@link #EXTERNAL_AGENT} is an
 * outside agent's suggestion, referenced by its {@code ENR-} request: its
 * statement is that agent's words, never a person's testimony, and only the
 * enrichment path may write it ({@link PainRegister#proposeExternalSuggestion}); a
 * rewording of such a pain inherits it, whoever proposes the rewording.
 */
public enum PainOrigin {
    CONVERSATION,
    AGENT_CONVERSATION,
    REVIEW,
    SEED,
    EXTERNAL_AGENT,
    /** ADR-106: an agent revealed it when EdrakQi asked (a PRR- request), with the person's words as evidence. */
    AGENT_REPORT,
    /** ADR-107: EdrakQi tied the pain to a design it composed from its kernels (a CPS- composition); edges only. */
    COMPOSITION;

    /** Whether an {@code originRef} must accompany this origin. */
    public boolean requiresReference() {
        return this != SEED;
    }
}
