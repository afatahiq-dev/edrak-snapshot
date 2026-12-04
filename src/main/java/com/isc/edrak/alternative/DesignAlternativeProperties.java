package com.isc.edrak.alternative;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Whether the manufacturing engine drafts and re-compares an experience's design alternatives (V159; ADR-100 part C),
 * and in which areas.
 *
 * @param draft {@code EDRAK_MANUFACTURING_DRAFT_ALTERNATIVES}, default on: the engine only proposes alternatives and
 *              appends comparisons; choosing one or setting one aside is always a person's act. Off, nothing is
 *              drafted or compared and Nawaar is never asked to put alternatives to an expert (JUDGE_ALTERNATIVES)
 * @param most  the most alternatives the engine keeps live for one experience (default 5)
 * @param areas {@code EDRAK_MANUFACTURING_DRAFT_ALTERNATIVES_AREAS}, comma-separated area codes: the scoped launch.
 *              Empty (the default here) is every area; production's compose files default it to the pilot area
 *              ({@code food-surplus}). An experience is drafted for when one of its areas is listed; JUDGE_ALTERNATIVES
 *              is offered only in a conversation whose area is listed
 */
@ConfigurationProperties(prefix = "edrak.design-alternatives")
public record DesignAlternativeProperties(Boolean draft, Integer most, List<String> areas) {

    public DesignAlternativeProperties {
        draft = draft == null || draft;
        most = most == null || most < 2 ? 5 : most;
        areas = areas == null ? List.of() : areas.stream().filter(a -> a != null && !a.isBlank())
                .map(a -> a.strip().toLowerCase(Locale.ROOT)).distinct().toList();
    }

    /** Whether drafting is on for something in {@code areaCodes}: on, and every area or one of these listed. */
    public boolean draftsIn(Collection<String> areaCodes) {
        if (!draft) {
            return false;
        }
        if (areas.isEmpty()) {
            return true;
        }
        return areaCodes != null && areaCodes.stream().filter(a -> a != null)
                .anyMatch(a -> areas.contains(a.strip().toLowerCase(Locale.ROOT)));
    }
}
