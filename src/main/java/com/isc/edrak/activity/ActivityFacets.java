package com.isc.edrak.activity;

import java.util.List;

/**
 * What the log can be narrowed by, with how many rows each choice holds.
 *
 * <p>Each list is the most frequent {@value ActivityLog#FACETS} values; the
 * filters themselves accept any value.
 */
public record ActivityFacets(List<Counted> actors, List<Counted> actions, List<Counted> objectTypes,
                             List<Counted> agents, long total, long refused) {

    /**
     * @param actorType for an actor: HUMAN, AGENT or SYSTEM; otherwise null
     * @param agentId   for an actor that is an agent: its registered id; otherwise null
     */
    public record Counted(String value, long count, String actorType, String agentId) {
    }
}
