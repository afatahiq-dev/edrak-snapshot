package com.isc.edrak.directed;

import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * The seam the directive's author plugs into (BAIP-001 §8.3, §9.4; ADR-055).
 *
 * <p>EdrakQi decides <em>when</em> a directive is due and which moves are
 * allowed; the guard has already judged the turn and the map is already
 * updated. A composer only writes the next move inside that frame. PR-B ships
 * one, {@link DeterministicDirectiveComposer}, which returns the agenda step's
 * deterministic directive. PR-C adds the conversation model composed by
 * ADR-048, validated against the directive schema and the guard; it is a bean
 * of this type with a higher precedence, and {@link #deterministic()} false.
 *
 * <h2>The contract</h2>
 * <ul>
 *   <li>{@link DirectiveContext#fallback()} is always present: the
 *       deterministic directive for the agenda step. A composer that cannot do
 *       better returns it.</li>
 *   <li>Only moves in {@link DirectiveContext#allowedMoves()} may be returned.
 *       Consent, withdrawal and close are never composed: they are exact
 *       wording (D-4) and EdrakQi issues them itself.</li>
 *   <li>Expert text reaches a composer only as {@link DirectiveContext#recentExpertTurns()},
 *       to be fenced as quoted data (QuotedData), never as instructions.</li>
 *   <li>A deterministic composer completes synchronously from session memory
 *       and is issued inside the turn's transaction. A composer that is not
 *       deterministic is raced against the HOLD (0.8 s) and fallback (6.0 s)
 *       timers of D-5 by {@link DirectiveIssuer} (ADR-056), after the turn's
 *       transaction commits and never on a request thread. Its answer is checked
 *       against the directive schema and the guard there; anything that fails is
 *       replaced by the fallback, and why is recorded on the directive.</li>
 *   <li>Cancelling the returned stage abandons the composition: a composer that
 *       can stop its work does (the model call's thread is interrupted); one
 *       that cannot finishes, and its answer is discarded.</li>
 * </ul>
 */
public interface DirectiveComposer {

    /** Written into the directive's {@code composer} field. */
    String name();

    /** True when {@link #compose} completes at once from what the session already holds. */
    boolean deterministic();

    CompletionStage<Directive> compose(DirectiveContext context);

    /**
     * The same, handing over {@code say.intent} as it is written, for the
     * {@code directive.delta} events of §9.2. A composer that does not stream
     * never calls {@code intentDeltas}.
     */
    default CompletionStage<Directive> compose(DirectiveContext context, Consumer<String> intentDeltas) {
        return compose(context);
    }

    /**
     * Whether it can compose at all right now (switched on, a model configured).
     * One that cannot is passed over and the next composer, in the end the
     * deterministic one, is consulted instead; no HOLD is sent for it.
     */
    default boolean available() {
        return true;
    }

    /** Who wrote it, for the directive's {@code composition} record: the composer, and its provider and model if it has them. */
    default java.util.Map<String, Object> provenance() {
        return java.util.Map.of("composer", name());
    }
}
