package com.isc.edrak.enrichment;

import com.isc.edrak.common.Classification;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How enrichment is bounded: what may leave, how much is asked at once, and
 * when EdrakQi asks on its own.
 *
 * <p><strong>The ceiling.</strong> An enrichment request sends an experience's
 * name, intent and outcomes outside the boundary, to an agent ISC does not run.
 * That is the same act the managed embedding provider's ceiling governs
 * ({@code ProjectionCeiling}), and it is held to the same default for the same
 * reason: nothing above INTERNAL leaves until Compliance decides it may. A
 * request for a more sensitive experience is refused (422) and the refusal is
 * kept as an {@code ENR-} row, so the record shows it was asked and not sent.
 *
 * <p><strong>The actors</strong> (ADR-053 amendment 1). Helix is asked on a
 * dispatcher of its own, {@code helixThreads} threads wide, at most
 * {@code concurrency} calls at once; up to {@code queue} more wait, and a
 * request past that fails at once ("queue full") rather than make anyone wait.
 *
 * <p><strong>Automatic requests.</strong> With {@code auto} on (and Helix
 * configured), an experience version that is proposed or confirmed is asked
 * about once per kind, at most {@code autoPerHour} times an hour across the
 * instance; past that the request is recorded FAILED, "automatic limit
 * reached".
 *
 * <p><strong>In the background of a conversation</strong> (ADR-053 amendment
 * 3). With {@code background} on as well, EdrakQi asks while relationship
 * conversations go on, after a sync commits: about the facets it presses for,
 * about an experience matched in the conversation, and — once the person has
 * spoken {@code backgroundTurns} times with no experience in focus — about the
 * conversation's area and purpose. These take from the hourly allowance and,
 * within it, from a share of their own, {@code backgroundPerHour}, so
 * conversations can never spend what proposals need; at most
 * {@code backgroundPerTopic} for each topic a conversation is on (ADR-079) and
 * {@code backgroundPerSession} for the whole conversation, each conversation
 * looked at no more than once per {@code backgroundEvery}. A background ask
 * the allowance has no room for is not recorded: a later sync asks it.
 *
 * <p><strong>When the conversation moves to another topic</strong> (ADR-079
 * part 4). Once the person has spoken {@code backgroundTopicTurns} times on
 * the new topic, its subject is asked about by the conversation's area:
 * SIMILAR_EXPERIENCES, KNOWLEDGE and TRANSACTION_PATTERNS, once each per
 * topic. In SES-00000995 Helix was asked once, about the opening topic, and
 * its answers were offered for the 20 minutes the person spent on another.
 *
 * <p><strong>Weighing pains</strong> (ADR-053 amendment 2). A pain brought
 * that is not on the list is weighed (PAIN_WEIGHT) under an allowance of its
 * own, {@code painWeightPerHour}, never the one above: on 21–22 October 2026
 * Nawaar filed hundreds of near-identical pains, 712 weighings were asked in
 * seven hours, and the conversations going on at the time got one or two
 * asks each. A pain is weighed once — not again while a weighing of it waits
 * or after one was answered — and not when a pain of the same area, worded
 * near-identically, was weighed in the last day or is being weighed now. One
 * the allowance has no room for is recorded FAILED "automatic limit reached"
 * and waits: every {@code painWeightRetryEvery} the oldest of the last day are
 * asked again, as far as the hour has room.
 *
 * <p><strong>What Helix is asked, at most, in an hour</strong>
 * ({@link #helixPerHour()}): {@code autoPerHour} (experiences proposed or
 * confirmed, a draft's gaps, and conversations within their share) plus
 * {@code painWeightPerHour} — 28 by default. What a person asks for, and the
 * one retry of a request a restart interrupted, are not counted: a person's
 * request is theirs, and the retry was counted when it was first asked.
 *
 * @param ceiling        the most sensitive classification that may be sent; null means INTERNAL
 * @param auto           whether EdrakQi asks on its own after a proposal or confirmation; null means true
 * @param autoPerHour    automatic requests per rolling hour; null means 20
 * @param queue          requests that may wait for a free call; null means 200
 * @param concurrency    Helix calls at once; null means 2
 * @param helixThreads   threads of the Helix dispatcher; null means 4
 * @param recoverOnStart whether a start re-queues what a stop left open; null means true
 * @param background           whether EdrakQi asks in the background of conversations; null means true
 *                             ({@code EDRAK_ENRICHMENT_BACKGROUND_ENABLED}); effective only with {@code auto}
 * @param backgroundPerHour    the background share of {@code autoPerHour}; null means half of it, never more
 * @param backgroundPerSession background requests one conversation may cause over all its topics, the ceiling over
 *                             {@code backgroundPerTopic}; null means 12
 * @param backgroundTurns      the person's turns before a conversation with no experience in focus is asked about
 *                             by its area and purpose; null means 6
 * @param backgroundEvery      the least time between two looks at one conversation; null means 30 seconds
 * @param painWeightPerHour    pains weighed automatically per rolling hour, an allowance of their own; null means 8
 * @param painWeightRetryEvery how often a weighing that waited for the allowance is asked again; null means 5 minutes
 * @param backgroundPerTopic   background requests one conversation may cause while on one topic (ADR-079); null
 *                             means 4
 * @param backgroundTopicTurns the person's turns on a new topic before its subject is asked about (ADR-079); null
 *                             means 3
 */
@ConfigurationProperties(prefix = "edrak.enrichment")
public record EnrichmentProperties(Classification ceiling, Boolean auto, Integer autoPerHour, Integer queue,
                                   Integer concurrency, Integer helixThreads, Boolean recoverOnStart,
                                   Boolean background, Integer backgroundPerHour, Integer backgroundPerSession,
                                   Integer backgroundTurns, java.time.Duration backgroundEvery,
                                   Integer painWeightPerHour, java.time.Duration painWeightRetryEvery,
                                   Integer backgroundPerTopic, Integer backgroundTopicTurns) {

    public EnrichmentProperties {
        ceiling = ceiling == null ? Classification.INTERNAL : ceiling;
        auto = auto == null || auto;
        autoPerHour = autoPerHour == null ? 20 : Math.max(0, autoPerHour);
        queue = queue == null ? 200 : Math.max(1, queue);
        concurrency = concurrency == null ? 2 : Math.max(1, concurrency);
        helixThreads = helixThreads == null ? 4 : Math.max(concurrency, helixThreads);
        recoverOnStart = recoverOnStart == null || recoverOnStart;
        background = background == null || background;
        backgroundPerHour = backgroundPerHour == null ? autoPerHour / 2
                : Math.max(0, Math.min(autoPerHour, backgroundPerHour));
        backgroundPerSession = backgroundPerSession == null ? 12 : Math.max(0, backgroundPerSession);
        backgroundPerTopic = backgroundPerTopic == null ? 4 : Math.max(0, backgroundPerTopic);
        backgroundTopicTurns = backgroundTopicTurns == null ? 3 : Math.max(1, backgroundTopicTurns);
        backgroundTurns = backgroundTurns == null ? 6 : Math.max(1, backgroundTurns);
        backgroundEvery = backgroundEvery == null || backgroundEvery.isNegative()
                ? java.time.Duration.ofSeconds(30) : backgroundEvery;
        painWeightPerHour = painWeightPerHour == null ? 8 : Math.max(0, painWeightPerHour);
        painWeightRetryEvery = painWeightRetryEvery == null || painWeightRetryEvery.isNegative()
                || painWeightRetryEvery.isZero() ? java.time.Duration.ofMinutes(5) : painWeightRetryEvery;
    }

    /** The defaults, with this ceiling. */
    public static EnrichmentProperties defaults(Classification ceiling) {
        return new EnrichmentProperties(ceiling, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);
    }

    /**
     * The most automatic requests Helix is sent in a rolling hour: the experiences' allowance, which conversations
     * share, and the pains' of their own. A person's requests and a restart's one retry come on top.
     */
    public int helixPerHour() {
        return autoPerHour + painWeightPerHour;
    }

    /** Whether EdrakQi asks in the background of conversations: both switches on. */
    public boolean backgroundOn() {
        return auto && background;
    }

    /** Whether an experience of this classification may be described outside. Unclassified is refused. */
    public boolean admits(Classification classification) {
        return classification != null && ceiling.isAtLeastAsSensitiveAs(classification);
    }
}
