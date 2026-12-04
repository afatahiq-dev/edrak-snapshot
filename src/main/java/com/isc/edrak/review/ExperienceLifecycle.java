package com.isc.edrak.review;

import java.util.List;

/**
 * The state machine of an experience — the kernel of EdrakQi (the charter) —
 * from the moment it enters, in a conversation, to the moment it runs and
 * teaches. Every state is read from the record, never inferred; every
 * transition is an act, and the machine says whose.
 *
 * <pre>
 *  REVEALED ──record──▶ PROPOSED ──confirm──▶ CONFIRMED ──assemble+facets──▶ READY ──hand over──▶ HANDED_OVER
 *     (EdrakQi)          (person)      (authority)          (people + EdrakQi)         (person)
 *                                                                                          │ acknowledge (Labeeb)
 *                                                                                          ▼
 *                              LEARNING ◀──learning returns── RUNNING ◀──runs recorded── BUILDING
 *
 *  any state ──newer version confirmed──▶ SUPERSEDED · a proposal ──reject──▶ REJECTED
 * </pre>
 */
public final class ExperienceLifecycle {

    /** One state: its code, the order it sits in, what it means, whose act moves it on, and where on the console. */
    public record State(String code, int order, String title, String means, String actor, String moves, String where) {
    }

    public static final List<State> STATES = List.of(
            new State("REVEALED", 1, "Revealed", "EdrakQi saw it in a conversation — the pain, whom it serves, the outcome, the shape. Nothing is on the record yet.",
                    "EdrakQi", "The person presses Record on the reveal card (the area must be recognised first).", "Talk with EdrakQi"),
            new State("PROPOSED", 2, "Proposed", "On the record as a proposal, with the person's words as its evidence. Not yet what ISC knows.",
                    "the person", "The area's authority confirms it under What needs you; meanwhile EdrakQi walks the facets of its nature.", "What needs you · Experience review"),
            new State("CONFIRMED", 3, "Confirmed", "The area's authority signed it: this experience is what ISC intends.",
                    "the authority", "The assembly (the blueprint) is confirmed and every facet of its nature is covered by something confirmed.", "Experience review"),
            new State("READY", 4, "Ready to build", "Business approval and EdrakQi's verification both pass: the record can assemble it.",
                    "people + EdrakQi", "A person with authority over the area presses Hand to Labeeb to build.", "Experience review"),
            new State("HANDED_OVER", 5, "Handed to the builder", "A build request stands; Labeeb hears it in every relationship it opens until it acknowledges.",
                    "the person", "Labeeb acknowledges the request.", "Experience review · Labeeb's session"),
            new State("BUILDING", 6, "Being built", "Labeeb acknowledged and builds the app or mini-app from the blueprint; it closes only the capability gaps routed to the builder, and ISC closes the rest.",
                    "Labeeb", "Runs of the experience are recorded as episodes.", "Labeeb · MCP"),
            new State("RUNNING", 7, "Running", "The experience runs; episodes come back with what happened.",
                    "Labeeb / the capability agents", "A learning is proposed from the episodes.", "Experiences · Learning"),
            new State("LEARNING", 8, "Learning from runs", "Learnings from the runs are on the record; the next version starts from them.",
                    "the authority", "A new version is proposed and the machine turns again.", "Experience review"),
            new State("SUPERSEDED", 9, "Superseded", "A newer version was confirmed; this one is history, kept whole.", "the authority", "—", "Experiences"),
            new State("REJECTED", 10, "Rejected", "The authority declined it, or a newer draft overtook it; the reason is on the record.", "the authority", "—", "Experiences"));

    /** Where an experience stands now, and the one act that moves it. */
    public record Position(String state, int order, String title, String means, String actor, String moves, String where, List<String> passed) {
    }

    public static Position at(String code) {
        var s = STATES.stream().filter(x -> x.code().equals(code)).findFirst().orElse(STATES.get(0));
        var passed = STATES.stream().filter(x -> x.order() < s.order() && x.order() <= 8).map(State::code).toList();
        return new Position(s.code(), s.order(), s.title(), s.means(), s.actor(), s.moves(), s.where(), passed);
    }

    private ExperienceLifecycle() {
    }
}
