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
 *   <li>ISC's own models ({@code own-providers}: LabeebLLM over MCP) — no ceiling. The text stays with ISC, which is
 *       why the 25 September direction makes LabeebLLM the default.</li>
 *   <li>ISC's one gateway for language ({@code unified}, ADR-047) — ISC's own only while the address a person set on
 *       the console is on a host Compliance named ({@code own-hosts}). The address is typed, not built, and may point
 *       at a public gateway that relays to an outside vendor; so an unlisted host, or no list at all, is outside
 *       (mining checklist C-10; the owner, 10 December 2026). Naming {@code unified} in {@code own-providers} does
 *       not make it own: only its host does.</li>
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
    private final Set<String> ownHosts;
    private final java.util.function.Supplier<String> unifiedAddress;

    /** The gateway's provider name ({@code SwitchableConversationModel}): own only by its host. */
    static final String UNIFIED = "unified";

    @org.springframework.beans.factory.annotation.Autowired
    public OutboundChatCeiling(@Value("${edrak.console.chat.ceiling.outside:INTERNAL}") Classification outside,
                               @Value("${edrak.console.chat.ceiling.own-providers:labeeb}") List<String> own,
                               @Value("${edrak.console.chat.ceiling.own-hosts:}") List<String> ownHosts,
                               ObjectProvider<com.isc.edrak.console.model.UnifiedEndpointStore> unified,
                               ObjectProvider<ConversationModel> model) {
        this(outside, own, ownHosts, () -> {
            var store = unified == null ? null : unified.getIfAvailable();
            return store == null ? null : store.endpoint().baseUrl();
        }, model);
    }

    /** No host is ISC's: the gateway, wherever it points, is outside. */
    public OutboundChatCeiling(Classification outside, List<String> own, ObjectProvider<ConversationModel> model) {
        this(outside, own, List.of(), () -> null, model);
    }

    OutboundChatCeiling(Classification outside, List<String> own, List<String> ownHosts,
                        java.util.function.Supplier<String> unifiedAddress, ObjectProvider<ConversationModel> model) {
        this.outside = outside == null ? Classification.INTERNAL : outside;
        this.own = normalised(own);
        this.ownHosts = normalised(ownHosts);
        this.unifiedAddress = unifiedAddress;
        this.model = model;
    }

    private static Set<String> normalised(List<String> values) {
        return values == null ? Set.of() : values.stream().filter(p -> p != null && !p.isBlank())
                .map(p -> p.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    /** The ceiling under a provider outside ISC. */
    @Override
    public Classification outside() {
        return outside;
    }

    /** Whether this provider runs outside ISC. An unnamed provider is not known to be ISC's, so it is outside. */
    public boolean isOutside(String provider) {
        if (provider == null || provider.isBlank()) {
            return true;
        }
        var name = provider.strip().toLowerCase(Locale.ROOT);
        if (UNIFIED.equals(name)) {
            return !onAnOwnHost(unifiedAddress.get());
        }
        return !own.contains(name);
    }

    /**
     * Whether this address's host is one Compliance named as ISC's: the host itself, or, for an entry that starts
     * with a dot ({@code .isc.example}), any host under it. An address that does not parse has no host, so it is not.
     */
    boolean onAnOwnHost(String address) {
        if (address == null || address.isBlank() || ownHosts.isEmpty()) {
            return false;
        }
        String host;
        try {
            host = java.net.URI.create(address.strip()).getHost();
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (host == null || host.isBlank()) {
            return false;
        }
        var h = host.toLowerCase(Locale.ROOT);
        return ownHosts.stream().anyMatch(entry -> entry.startsWith(".")
                ? h.endsWith(entry) && h.length() > entry.length()
                : h.equals(entry));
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
