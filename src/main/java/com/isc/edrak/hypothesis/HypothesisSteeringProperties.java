package com.isc.edrak.hypothesis;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.util.List;
import java.util.Locale;

/**
 * Whether, and where, the INVESTIGATE move chooses between a pain's competing hypotheses (ADR-102 part C).
 *
 * @param enabled           {@code EDRAK_HYPOTHESIS_STEERING}, default on. Off, the INVESTIGATE move is as before part
 *                          C: challenges first, oldest first, no rationale, no snapshot
 * @param areas             {@code EDRAK_HYPOTHESIS_STEERING_AREAS}, comma-separated area codes: the scoped launch.
 *                          Empty (the default here) is every area; production's compose files default it to
 *                          {@code food-surplus}
 * @param establishSupport  the standing a hypothesis needs to be established (default 2 validated stances)
 * @param establishMargin   its margin over the next hypothesis (default 2)
 * @param establishValidators ADR-103 E (A-10): the distinct people, none the pain's proposer or testimony owner,
 *                          its validated support must come from (default 2, never fewer); standing rules count as one
 */
@ConfigurationProperties(prefix = "edrak.hypothesis-steering")
public record HypothesisSteeringProperties(Boolean enabled, List<String> areas, Integer establishSupport,
                                           Integer establishMargin, Integer establishValidators) {

    public HypothesisSteeringProperties(Boolean enabled, List<String> areas, Integer establishSupport,
                                        Integer establishMargin) {
        this(enabled, areas, establishSupport, establishMargin, null);
    }

    @ConstructorBinding
    public HypothesisSteeringProperties {
        establishValidators = establishValidators == null || establishValidators < 2 ? 2 : establishValidators;
        enabled = enabled == null || enabled;
        areas = areas == null ? List.of() : areas.stream().filter(a -> a != null && !a.isBlank())
                .map(a -> a.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        establishSupport = establishSupport == null || establishSupport < 1 ? 2 : establishSupport;
        establishMargin = establishMargin == null || establishMargin < 1 ? 2 : establishMargin;
    }

    /** Whether a pain of {@code areaCode} is steered: on, and every area or this one listed. */
    public boolean steers(String areaCode) {
        if (!enabled) {
            return false;
        }
        return areas.isEmpty() || (areaCode != null && areas.contains(areaCode.strip().toLowerCase(Locale.ROOT)));
    }

    public HypothesisWeighing.Rules rules() {
        return new HypothesisWeighing.Rules(establishSupport, establishMargin, establishValidators);
    }
}
