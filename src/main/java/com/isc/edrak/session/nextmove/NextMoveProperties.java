package com.isc.edrak.session.nextmove;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;
import java.util.List;

/**
 * EdrakQi's turn in the answer to every sync (owner, 19 October 2026).
 *
 * @param enabled       the sync's answer carries {@code edrakqi}, EdrakQi's next move; on unless set false
 *                      ({@code EDRAK_SYNC_NEXT_MOVE_ENABLED}). Off, the answer is the receipt it always was
 * @param budget        the most a sync waits for its next move: a sync is a hot path (hundreds a conversation), so
 *                      past this the answer carries the last move already worked out, the overrun is counted, and the
 *                      move being worked out lands on the next sync. Fifty milliseconds
 * @param refresh       the least time between two background reads of one conversation (the experiences its agent
 *                      recalled, the facets of the experience in focus, what the vision still asks): read off the
 *                      sync's thread, they land on a later sync. Ten seconds
 * @param setAsideAfter how many of the agent's turns a move may be shown and not acted on before it steps aside for
 *                      the next one, for the rest of the conversation ({@code EDRAK_SYNC_NEXT_MOVE_SET_ASIDE_AFTER},
 *                      default 3; 0 never sets one aside). SES-00001000 was sent SUG-00000924's HELIX_SUGGESTS 260
 *                      times: it stood until an outcome was recorded, and none ever was
 * @param topicBoundary a move resting on what was said before the conversation's current topic began is dropped
 *                      (ADR-079 part 3; {@code EDRAK_SYNC_NEXT_MOVE_TOPIC_BOUNDARY}, default true). SES-00000995 was
 *                      directed to game-code moves for twenty minutes while the person designed surplus routing
 * @param reservedSlot  a customer conversation's {@code EXPERT_PAIN_PROBE}, and a business agent's {@code LANDSCAPE},
 *                      always has one of the three slots ({@code EDRAK_SYNC_NEXT_MOVE_RESERVED_SLOT}, default true).
 *                      Off, it is offered only when fewer than three other moves stand, as before
 * @param closeScope    when the person closes the scope ("that's the MVP") and nothing from the topic is proposed,
 *                      {@code CLOSE_WELL} asks for it to be proposed first ({@code EDRAK_SYNC_NEXT_MOVE_CLOSE_SCOPE},
 *                      default true)
 * @param closingScope  what the person says to close the scope: «خل نوقف هنا», «هذا MVP», "let's stop here".
 *                      Empty: the built-in list ({@code EDRAK_SYNC_NEXT_MOVE_CLOSING_SCOPE_CUES}, comma-separated)
 * @param goodbye       what an agent says to take its leave: «مع السلامة», "goodbye". Empty: the built-in list
 * @param agreeing      the person's short answer agreeing or saying goodbye back: «صح», «باي», "ok". Empty: the
 *                      built-in list
 * @param kindRestsAfter how many moves of one kind may step aside in one conversation before the kind rests for the
 *                      rest of it ({@code EDRAK_SYNC_NEXT_MOVE_KIND_RESTS_AFTER}, default 8; 0 never rests one): each
 *                      object set aside stays aside, and this bounds a stream of new ones of one kind. Never
 *                      FILL_FACET (ADR-088): an experience's facets rotate instead
 * @param unheededRestsAfter how many unrecorded-words asks ({@code PROPOSE_UNRECORDED}) may step aside before the kind
 *                      rests, while the agent has proposed nothing at all from the conversation
 *                      ({@code EDRAK_SYNC_NEXT_MOVE_UNHEEDED_RESTS_AFTER}, default 3; 0 leaves it to
 *                      {@code kind-rests-after}). SES-00001290 (14 November 2026): Labeeb proposed nothing and let eight
 *                      such asks pass, one after another, each a new object, while the person priced three tiers. Once
 *                      the agent proposes anything, the kind is back under {@code kind-rests-after}
 * @param facetRounds   how many times one missing facet of an experience in play may be shown in one conversation
 *                      ({@code EDRAK_SYNC_NEXT_MOVE_FACET_ROUNDS}, default 3; ADR-088): set aside, it comes back once
 *                      every other missing facet was asked, so EdrakQi insists without repeating one question for
 *                      ever. 1 is the step-aside of before
 */
@ConfigurationProperties(prefix = "edrak.sync-next-move")
public record NextMoveProperties(Boolean enabled, Duration budget, Duration refresh, Integer setAsideAfter,
                                 Boolean topicBoundary, Boolean reservedSlot, Boolean closeScope,
                                 List<String> closingScope, List<String> goodbye, List<String> agreeing,
                                 Integer kindRestsAfter, Integer facetRounds, Integer unheededRestsAfter) {

    public static final int DEFAULT_SET_ASIDE_AFTER = 3;
    public static final int DEFAULT_KIND_RESTS_AFTER = 8;
    public static final int DEFAULT_FACET_ROUNDS = 3;
    public static final int DEFAULT_UNHEEDED_RESTS_AFTER = 3;

    @ConstructorBinding
    public NextMoveProperties {
        enabled = enabled == null || enabled;
        budget = budget == null || budget.isNegative() || budget.isZero() ? Duration.ofMillis(50) : budget;
        refresh = refresh == null || refresh.isNegative() ? Duration.ofSeconds(10) : refresh;
        setAsideAfter = setAsideAfter == null || setAsideAfter < 0 ? DEFAULT_SET_ASIDE_AFTER : setAsideAfter;
        topicBoundary = topicBoundary == null || topicBoundary;
        reservedSlot = reservedSlot == null || reservedSlot;
        closeScope = closeScope == null || closeScope;
        closingScope = orDefault(closingScope, NextMoveCues.CLOSING_SCOPE);
        goodbye = orDefault(goodbye, NextMoveCues.GOODBYE);
        agreeing = orDefault(agreeing, NextMoveCues.AGREEING);
        kindRestsAfter = kindRestsAfter == null || kindRestsAfter < 0 ? DEFAULT_KIND_RESTS_AFTER : kindRestsAfter;
        facetRounds = facetRounds == null || facetRounds < 1 ? DEFAULT_FACET_ROUNDS : facetRounds;
        unheededRestsAfter = unheededRestsAfter == null || unheededRestsAfter < 0 ? DEFAULT_UNHEEDED_RESTS_AFTER
                : unheededRestsAfter;
    }

    /** The default for unheeded asks: as every caller before it was written. */
    public NextMoveProperties(Boolean enabled, Duration budget, Duration refresh, Integer setAsideAfter,
                              Boolean topicBoundary, Boolean reservedSlot, Boolean closeScope,
                              List<String> closingScope, List<String> goodbye, List<String> agreeing,
                              Integer kindRestsAfter, Integer facetRounds) {
        this(enabled, budget, refresh, setAsideAfter, topicBoundary, reservedSlot, closeScope, closingScope, goodbye,
                agreeing, kindRestsAfter, facetRounds, null);
    }

    /** The default facet rounds: as every caller before them was written. */
    public NextMoveProperties(Boolean enabled, Duration budget, Duration refresh, Integer setAsideAfter,
                              Boolean topicBoundary, Boolean reservedSlot, Boolean closeScope,
                              List<String> closingScope, List<String> goodbye, List<String> agreeing,
                              Integer kindRestsAfter) {
        this(enabled, budget, refresh, setAsideAfter, topicBoundary, reservedSlot, closeScope, closingScope, goodbye,
                agreeing, kindRestsAfter, null);
    }

    /** The defaults for what came after the closing cues: as every caller before them was written. */
    public NextMoveProperties(Boolean enabled, Duration budget, Duration refresh, Integer setAsideAfter,
                              Boolean topicBoundary, Boolean reservedSlot, Boolean closeScope,
                              List<String> closingScope, List<String> goodbye, List<String> agreeing) {
        this(enabled, budget, refresh, setAsideAfter, topicBoundary, reservedSlot, closeScope, closingScope, goodbye,
                agreeing, null, null);
    }

    /** The default cool-down: as every caller before it was written. */
    public NextMoveProperties(Boolean enabled, Duration budget, Duration refresh) {
        this(enabled, budget, refresh, null);
    }

    /** The defaults for what came after the cool-down: as every caller before them was written. */
    public NextMoveProperties(Boolean enabled, Duration budget, Duration refresh, Integer setAsideAfter) {
        this(enabled, budget, refresh, setAsideAfter, null, null, null, null, null, null);
    }

    private static List<String> orDefault(List<String> given, List<String> builtIn) {
        if (given == null) {
            return builtIn;
        }
        var kept = given.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
        return kept.isEmpty() ? builtIn : kept;
    }
}
