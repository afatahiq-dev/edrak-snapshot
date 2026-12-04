package com.isc.edrak.session;

import java.util.LinkedHashMap;
import java.util.List;

/**
 * One conversation per agent, out of a set of candidates.
 *
 * <p>Ruling R-C (2026-10-01) settled that an act carries its conversation: a
 * notice belongs in the session the act happened in and no other. The routes
 * that fan out had no way to honour that and so addressed the principal's
 * every live session, which is how one proposal came to tell 414 conversations
 * that a proposal had been made in them.
 *
 * <p>The ruling was applied to the proposal route on 1 October and to
 * {@code raiseAll} on 4 October. This holds the rule in one place because a
 * third caller appeared — {@code raiseForTouched} — whose candidates are
 * <em>not</em> one agent's sessions but every session that handled an object,
 * across agents. That difference matters and is the reason the grouping is
 * per agent rather than a single winner overall: a materiality predicate is a
 * real one, so when two agents have each genuinely handled a superseded
 * object, both are owed the notice. Collapsing to one conversation outright
 * would silence the second agent, trading a flood for a loss.
 *
 * <p>Within an agent's group the origin session wins when it is a candidate,
 * because that is the conversation the act is actually true of. Otherwise the
 * most recently active one is taken, and that is a guess — see the warning in
 * {@link OriginSession} about guessing, which this cannot honour while
 * {@code edrak.recall} carries no session id to be right with.
 */
public final class OneConversationEach {

    private OneConversationEach() {
    }

    /**
     * Picks one conversation per agent from {@code candidates}, preserving the
     * order the agents first appear in.
     *
     * @param candidates sessions already filtered for relevance by the caller —
     *                   live, or having touched the object. This narrows
     *                   breadth; it does not decide who is interested.
     */
    public static List<AgentSession> from(List<AgentSession> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        var origin = OriginSession.current();
        var oneEach = new LinkedHashMap<String, AgentSession>();
        for (var session : candidates) {
            oneEach.merge(session.getAgentId(), session, (a, b) -> better(a, b, origin));
        }
        return List.copyOf(oneEach.values());
    }

    /**
     * The one conversation an act of the caller's own belongs in.
     *
     * <p>Distinct from {@link #from} because the candidates are the actor's own
     * sessions rather than other interested parties, so the origin is not a
     * tiebreak — it is the answer. Three cases, and the third is the one worth
     * stating:
     *
     * <ul>
     *   <li>The origin is named and among the candidates: that conversation,
     *       which is the ruling honoured exactly.</li>
     *   <li>No origin is named: one per agent, most recently active. A guess,
     *       and openly transitional — it exists so an agent that has not yet
     *       started sending its session id still hears what a recall surfaced,
     *       and it goes when they all do.</li>
     *   <li>An origin is named and is <em>not</em> among the candidates: no
     *       conversation. The caller named a session that is not theirs or is
     *       not live, and falling back to a guess there would put the notice in
     *       a conversation the caller did not ask for while believing it had
     *       said where it belonged. Silence is the honest answer; the act still
     *       reaches the review queue and the audit log.</li>
     * </ul>
     */
    public static List<AgentSession> theActorsOwn(List<AgentSession> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        var origin = OriginSession.current();
        if (origin == null) {
            return from(candidates);
        }
        return candidates.stream().filter(s -> origin.equals(s.getPublicId())).findFirst()
                .map(List::of).orElseGet(List::of);
    }

    private static AgentSession better(AgentSession a, AgentSession b, String origin) {
        if (origin != null) {
            if (origin.equals(a.getPublicId())) {
                return a;
            }
            if (origin.equals(b.getPublicId())) {
                return b;
            }
        }
        return moreRecent(a, b);
    }

    /** The conversation an agent is likeliest to be listening on. */
    private static AgentSession moreRecent(AgentSession a, AgentSession b) {
        var left = a.getLastActivityAt() == null ? a.getOpenedAt() : a.getLastActivityAt();
        var right = b.getLastActivityAt() == null ? b.getOpenedAt() : b.getLastActivityAt();
        if (left == null) {
            return b;
        }
        if (right == null) {
            return a;
        }
        return right.isAfter(left) ? b : a;
    }
}
