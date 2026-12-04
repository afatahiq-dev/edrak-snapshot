package com.isc.edrak.session.topic;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * How a conversation follows its topic (ADR-079, owner, 22 October 2026, after SES-00000995).
 *
 * @param enabled        whether shifts are detected at all ({@code EDRAK_TOPIC_ENABLED}, default true); off, every
 *                       conversation stays on its opening topic (its purpose), as before V117, and nothing is written
 * @param window         how many of the digest's latest settled judgements must share a topic the conversation never
 *                       had, for the topic to have moved ({@code EDRAK_TOPIC_WINDOW}, default and least
 *                       {@value TopicCues#MIN_WINDOW}: three answers on a new sub-aspect moved it falsely); as many
 *                       judged answers under the current topic must come before them
 * @param focusTurns     at most this many of the person's latest turns since the topic began go into
 *                       {@link Topic#focusText()} ({@code EDRAK_TOPIC_FOCUS_TURNS}, default 8)
 * @param focusChars     and at most this many characters in all ({@code EDRAK_TOPIC_FOCUS_CHARS}, default 1500)
 * @param cacheTtl       how long a read topic is kept in memory before it is read again, so another instance's shift
 *                       is seen ({@code EDRAK_TOPIC_CACHE_TTL}, default PT30S); turns synced here refresh it at once
 * @param rejecting      the person turns the whole topic down: «ما اريد هذا», "not this". Empty: the built-in list
 * @param wanting        the person says what they want: «أريد», "I want". Empty: the built-in list
 * @param instead        the person wants something in place of this: «بدل», "instead"; it only ends a subject.
 *                       Empty: the built-in list
 * @param talkingAbout   the person names what to talk about: «خلّي نحچي عن», "let's talk about". Empty: built-in
 * @param changing       the person changes the subject: «نغير الموضوع», "change the subject". Empty: built-in
 * @param clarifying     the person corrects how they were read: «مو هذا قصدي», "that's not what I meant"; a turn
 *                       holding one never moves the topic. Empty: built-in
 */
@ConfigurationProperties(prefix = "edrak.topic")
public record TopicProperties(Boolean enabled, Integer window, Integer focusTurns, Integer focusChars,
                              Duration cacheTtl, List<String> rejecting, List<String> wanting, List<String> instead,
                              List<String> talkingAbout, List<String> changing, List<String> clarifying) {

    public TopicProperties {
        enabled = enabled == null || enabled;
        window = window == null || window < TopicCues.MIN_WINDOW ? TopicCues.MIN_WINDOW : window;
        focusTurns = focusTurns == null || focusTurns < 1 ? 8 : focusTurns;
        focusChars = focusChars == null || focusChars < 200 ? 1500 : focusChars;
        cacheTtl = cacheTtl == null || cacheTtl.isNegative() ? Duration.ofSeconds(30) : cacheTtl;
        rejecting = orDefault(rejecting, TopicCues.REJECTING);
        wanting = orDefault(wanting, TopicCues.WANTING);
        instead = orDefault(instead, TopicCues.INSTEAD);
        talkingAbout = orDefault(talkingAbout, TopicCues.TALKING_ABOUT);
        changing = orDefault(changing, TopicCues.CHANGING);
        clarifying = orDefault(clarifying, TopicCues.CLARIFYING);
    }

    private static List<String> orDefault(List<String> given, List<String> builtIn) {
        if (given == null) {
            return builtIn;
        }
        var kept = given.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
        return kept.isEmpty() ? builtIn : kept;
    }

    public static TopicProperties defaults() {
        return new TopicProperties(null, null, null, null, null, null, null, null, null, null, null);
    }
}
