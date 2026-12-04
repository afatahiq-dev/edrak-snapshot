package com.isc.edrak.standingrule;

import com.isc.edrak.common.Classification;

import java.time.Instant;

/**
 * A standing rule ({@code RUL-########}, owner, 18 October 2026): a person with authority over an area confirms,
 * once, the conditions under which EdrakQi confirms knowledge in that area in that person's name and the rule's.
 * Knowledge only; never pains, experiences, personas or the Constitution; never an area kept manual.
 *
 * @param minDistinctPeople                 distinct people whose words (or whose representing agent's) it rests on
 * @param allowOnePersonPlusConfirmedSource one person suffices when the knowledge matches a confirmed source
 * @param ceiling                           the highest classification it may confirm
 * @param dailyCap                          how many it may confirm in a day
 */
public record StandingRule(String ref, long version, String domainCode, int minDistinctPeople,
                           boolean allowOnePersonPlusConfirmedSource, Classification ceiling, int dailyCap,
                           StandingRuleState state, String proposedBy, String confirmedBy, Instant confirmedAt) {
}
