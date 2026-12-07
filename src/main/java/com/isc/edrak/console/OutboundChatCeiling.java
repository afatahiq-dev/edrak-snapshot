package com.isc.edrak.console;

import com.isc.edrak.common.Classification;
import com.isc.edrak.console.model.ConversationModel;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The most sensitive classification the console's conversation model may be shown when that model runs outside ISC
 * (F-014; the owner, 5 December 2026: "apply it to outside providers only").
 *
 * <p>Every other path that sends EdrakQi's material to a model holds it to a ceiling: projection
 * ({@code ProjectionCeiling}), Helix ({@code edrak.enrichment.ceiling}), the gate's advice
 * ({@code edrak.constitution.gate.advice-ceiling}). The console chat had none: what a person was cleared to read, the
 * model was shown, whichever provider answered. This is that ceiling, and it applies by where the model runs:
 * <ul>
 *   <li>ISC's own models ({@code own-providers}: LabeebLLM over MCP, and ISC's one gateway for language) — no
 *       ceiling. The text stays with ISC, which is why the 25 September direction makes LabeebLLM the default.</li>
 *   <li>Any other provider (Anthropic, an OpenAI-compatible endpoint) — {@code outside}, INTERNAL by default.</li>
 * </ul>
 *
 * <p>It is held by lowering the clearance the conversation reads with, never by reading the model's words: a person
 * cleared above the ceiling reads, through the chat, as one cleared to the ceiling, so every check that already
 * refuses an uncleared reader withholds the same objects here — the tools called on EdrakQi's own MCP (which hear the
 * ceiling as {@link #HEADER} and can only lower a clearance with it), the context composed for each turn, and the
 * documents a turn cites. The person's own words are theirs to send and are not classified; as with the projection
 * ceiling, what a cleared person types still reaches the model they chose.
 *
 * <p>Raising {@code outside} is Compliance's decision, not a tuning knob; so is naming a provider as ISC's own.
 */
@Component
public class OutboundChatCeiling implements com.isc.edrak.common.ModelCeiling {

    /** The request header that lowers the clearance an MCP call is answered with; it never raises one. */
    public static final String HEADER = com.isc.edrak.security.CallerIdentityResolver.HEADER_CLEARANCE_CEILING;

    private final Classification outside;
    private final Set<String> own;
    private final ObjectProvider<ConversationModel> model;

    public OutboundChatCeiling(@Value("${edrak.console.chat.ceiling.outside:INTERNAL}") Classification outside,
                               @Value("${edrak.console.chat.ceiling.own-providers:labeeb,unified}") List<String> own,
                               ObjectProvider<ConversationModel> model) {
        this.outside = outside == null ? Classification.INTERNAL : outside;
        this.own = own == null ? Set.of() : own.stream().filter(p -> p != null && !p.isBlank())
                .map(p -> p.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        this.model = model;
    }

    /** The ceiling under a provider outside ISC. */
    @Override
    public Classification outside() {
        return outside;
    }

    /** Whether this provider runs outside ISC. An unnamed provider is not known to be ISC's, so it is outside. */
    public boolean isOutside(String provider) {
        return provider == null || provider.isBlank() || !own.contains(provider.strip().toLowerCase(Locale.ROOT));
    }

    /** The ceiling the conversation's model is held to now; null when ISC's own model answers, or none is configured. */
    @Override
    public Classification now() {
        var live = model.getIfAvailable();
        if (live == null || !live.configured()) {
            return null;
        }
        return isOutside(live.provider()) ? outside : null;
    }

    /**
     * Mining checklist C-10: whether a record of this classification may be put in front of the model that answers
     * now. Always, when ISC's own model answers; under an outside provider, only within {@link #outside}, and an
     * unclassified record never.
     */
    @Override
    public boolean admits(Classification classification) {
        var ceiling = now();
        return ceiling == null || (classification != null && ceiling.isAtLeastAsSensitiveAs(classification));
    }

    /**
     * Whether words with no classification of their own may go to the model that answers now: judged by their
     * confidentiality marker ({@link com.isc.edrak.directed.Phrases#classificationOf}), the rule every outbound path
     * uses for a person's words. Null and blank words carry nothing.
     */
    @Override
    public boolean admitsWords(String words) {
        return words == null || words.isBlank()
                || admits(com.isc.edrak.directed.Phrases.classificationOf(words));
    }

    /** The provider answering now, for the words a person is told; empty when none is configured. */
    public String providerNow() {
        var live = model.getIfAvailable();
        return live == null ? "" : live.provider();
    }

    /** Whether this caller reads above the ceiling that holds now: the turn reads as {@link #capped}, not as them. */
    public boolean above(CallerIdentity caller) {
        var ceiling = now();
        return ceiling != null && caller != null && caller.clearance() != ceiling
                && caller.clearance().isAtLeastAsSensitiveAs(ceiling);
    }

    /** This caller reading through a model held to the ceiling: the same caller, cleared no higher than it. */
    public CallerIdentity capped(CallerIdentity caller) {
        return above(caller) ? lowered(caller, now()) : caller;
    }

    static CallerIdentity lowered(CallerIdentity caller, Classification ceiling) {
        return new CallerIdentity(caller.subject(), caller.actorType(), caller.agentId(), caller.function(), ceiling,
                caller.scopes());
    }
}
