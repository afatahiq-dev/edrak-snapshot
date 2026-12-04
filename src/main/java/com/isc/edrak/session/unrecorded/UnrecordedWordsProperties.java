package com.isc.edrak.session.unrecorded;

import com.isc.edrak.common.Classification;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How EdrakQi listens for words said and never proposed (owner, 19 October 2026).
 *
 * @param enabled        whether it listens at all ({@code EDRAK_UNRECORDED_WORDS_ENABLED}, default true: it only asks
 *                       the agent, it never proposes)
 * @param model          whether EdrakQi's conversation model reads the turns ({@code EDRAK_UNRECORDED_WORDS_MODEL},
 *                       default true); off, the bilingual cue phrases find the sentence
 * @param cap            at most this many findings per look, so one long sync is not a storm (default 5)
 * @param modelTimeout   how long the model is waited on before the cues answer instead (default PT30S)
 * @param modelMaxTokens the output ceiling of one reading (default 1200)
 * @param modelCeiling   the most sensitive words that may be sent to the model, an external provider (default
 *                       INTERNAL, as for the constitutional gate's advice and enrichment). A turn above it is read by
 *                       the cues only
 */
@ConfigurationProperties(prefix = "edrak.unrecorded-words")
public record UnrecordedWordsProperties(Boolean enabled, Boolean model, Integer cap, Duration modelTimeout,
                                        Integer modelMaxTokens, Classification modelCeiling) {

    public UnrecordedWordsProperties {
        enabled = enabled == null || enabled;
        model = model == null || model;
        cap = cap == null || cap < 1 ? 5 : cap;
        modelTimeout = modelTimeout == null ? Duration.ofSeconds(30) : modelTimeout;
        modelMaxTokens = modelMaxTokens == null || modelMaxTokens < 200 ? 1200 : modelMaxTokens;
        modelCeiling = modelCeiling == null ? Classification.INTERNAL : modelCeiling;
    }

    public static UnrecordedWordsProperties defaults() {
        return new UnrecordedWordsProperties(null, null, null, null, null, null);
    }
}
