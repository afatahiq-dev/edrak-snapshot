package com.isc.edrak.resonance;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * The shadow resonance switch.
 *
 * <p>Bound by hand rather than annotated, for the reason
 * {@code GeometryProperties} gives: {@code @ConfigurationPropertiesScan} would
 * register it in every context whether the feature is on or not, and the claim
 * being made here is that with the switch off this package contributes
 * <em>zero</em> beans — a claim a test can assert by counting rather than by
 * arguing about a branch.
 *
 * @param enabled    the whole feature. Absent means off, and off means nothing
 *                   in this package is constructed. It must stay off in
 *                   production until the evidence says otherwise, and even
 *                   on it changes no retrieval result
 * @param maxTurns   how many of a conversation's human turns the session state
 *                   is built from, newest first. Bounded because a long
 *                   conversation would otherwise embed its whole history on
 *                   every turn
 * @param topN       how many of production's candidates are measured. The point
 *                   is to compare rankings, not to score the corpus
 */
public record ResonanceProperties(boolean enabled, int maxTurns, int topN) {

    public ResonanceProperties {
        maxTurns = maxTurns <= 0 ? 24 : maxTurns;
        topN = topN <= 0 ? 10 : topN;
    }

    static ResonanceProperties from(Environment environment) {
        return Binder.get(environment).bind("edrak.resonance", ResonanceProperties.class)
                .orElseGet(() -> new ResonanceProperties(false, 24, 10));
    }
}
