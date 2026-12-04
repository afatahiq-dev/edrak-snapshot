package com.isc.edrak.session.settled;

import com.isc.edrak.common.Classification;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How EdrakQi keeps what a conversation has already settled (owner, 19 October 2026, after SES-00000638).
 *
 * @param enabled        whether it keeps the digest at all ({@code EDRAK_SETTLED_ENABLED}, default true: it only
 *                       tells the agent what the person already answered); off, resume and sync carry no
 *                       {@code settled} and no {@code digestVersion}
 * @param model          whether EdrakQi's conversation model judges the answers ({@code EDRAK_SETTLED_MODEL}, default
 *                       true); off, the deterministic pairing and cue phrases judge alone
 * @param debounce       how long after a sync the digest waits for the conversation to go on before it reads
 *                       (default PT20S); a resume catches up at once, without the model
 * @param tick           how often the timer looks for sessions whose debounce has passed (default PT5S)
 * @param points         at most this many settled points handed to the agent of the current topic (default 80);
 *                       every undecided point and every contradiction of the topic is handed over whatever their
 *                       number. Until 16 November 2026 it was 30, the most recent: SES-00001294 reached 42 points and
 *                       the agent lost the first twelve (who the app is for, its goal, how students study today), then
 *                       asked "who is the audience?" again
 * @param foundation     beyond {@code points}, how many of the topic's first points are kept with the most recent
 *                       (default 10): the first answers frame the conversation and are what an agent asks again
 *                       when they go
 * @param modelTimeout   how long the model is waited on before the cues judge instead (default PT30S)
 * @param modelMaxTokens the output ceiling of one judgement (default 1500)
 * @param modelCeiling   the most sensitive words that may be sent to the model, an external provider (default
 *                       INTERNAL, as for the unrecorded-words finder). An answer above it is judged by the cues
 */
@ConfigurationProperties(prefix = "edrak.settled")
public record SettledProperties(Boolean enabled, Boolean model, Duration debounce, Duration tick, Integer points,
                                Duration modelTimeout, Integer modelMaxTokens, Classification modelCeiling,
                                Integer foundation) {

    public SettledProperties {
        enabled = enabled == null || enabled;
        model = model == null || model;
        debounce = debounce == null || debounce.isNegative() ? Duration.ofSeconds(20) : debounce;
        tick = tick == null || tick.isNegative() || tick.isZero() ? Duration.ofSeconds(5) : tick;
        points = points == null || points < 1 ? 80 : points;
        foundation = foundation == null || foundation < 0 ? 10 : Math.min(foundation, points);
        modelTimeout = modelTimeout == null ? Duration.ofSeconds(30) : modelTimeout;
        modelMaxTokens = modelMaxTokens == null || modelMaxTokens < 200 ? 1500 : modelMaxTokens;
        modelCeiling = modelCeiling == null ? Classification.INTERNAL : modelCeiling;
    }

    public static SettledProperties defaults() {
        return new SettledProperties(null, null, null, null, null, null, null, null, null);
    }
}
