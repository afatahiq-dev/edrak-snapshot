package com.isc.edrak.session.unrecorded;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;

/**
 * When EdrakQi asks an agent to propose what a person said and nobody proposed (owner, 19 October 2026). The
 * finder's own switches (whether to read the turns, with a model or without) live beside these under the same
 * prefix; these say when the asking happens.
 *
 * @param enabled EdrakQi reacts to people's words at all; on unless set false. It only ever asks
 * @param prompt  the asking: the {@code UNRECORDED_WORDS} intervention
 */
@ConfigurationProperties(prefix = "edrak.unrecorded-words")
public record UnrecordedWordsPromptProperties(Boolean enabled, Prompt prompt) {

    public UnrecordedWordsPromptProperties {
        enabled = enabled == null || enabled;
        prompt = prompt == null ? new Prompt(null, null, null, null, null, null) : prompt;
    }

    /** Both switches: off at either, nothing is asked. */
    public boolean asks() {
        return enabled && prompt.enabled();
    }

    /**
     * @param enabled    the intervention is raised; on unless set false (the suite turns it off, as it does every
     *                   timer, and the tests that rehearse it turn it on)
     * @param debounce   after turns land, how long EdrakQi waits for the conversation to go on before it looks, and
     *                   the least time between two looks at one session: a sync every few seconds is one look, not
     *                   one per sync. Twenty seconds
     * @param tick       how often the waiting sessions are looked at
     * @param perSession  the most {@code UNRECORDED_WORDS} one conversation hears while it is open, whatever its
     *                    topics ({@code EDRAK_UNRECORDED_WORDS_PER_SESSION}, 12; the closing summary is apart):
     *                    EdrakQi asks, it does not nag
     * @param perTopic    the most it hears about one topic ({@code EDRAK_UNRECORDED_WORDS_PER_TOPIC}, 6; ADR-079). In
     *                    SES-00000995 all six asks of the session were spent on the opening topic, at night, and
     *                    nothing the person said about surplus food the next day could be asked about
     * @param expireAfter an ask older than this is never put to the agent again as a next move
     *                    ({@code EDRAK_UNRECORDED_WORDS_EXPIRE_AFTER}, PT24H): the person has moved on from it
     */
    public record Prompt(Boolean enabled, Duration debounce, Duration tick, Integer perSession, Integer perTopic,
                         Duration expireAfter) {

        @ConstructorBinding
        public Prompt {
            enabled = enabled == null || enabled;
            debounce = debounce == null || debounce.isNegative() ? Duration.ofSeconds(20) : debounce;
            tick = tick == null || tick.isNegative() || tick.isZero() ? Duration.ofSeconds(5) : tick;
            perSession = perSession == null || perSession < 0 ? 12 : perSession;
            perTopic = perTopic == null || perTopic < 0 ? 6 : perTopic;
            expireAfter = expireAfter == null || expireAfter.isNegative() || expireAfter.isZero()
                    ? Duration.ofHours(24) : expireAfter;
        }

        /** The per-topic cap and the expiry at their defaults, as every caller before them was written. */
        public Prompt(Boolean enabled, Duration debounce, Duration tick, Integer perSession) {
            this(enabled, debounce, tick, perSession, null, null);
        }
    }
}
