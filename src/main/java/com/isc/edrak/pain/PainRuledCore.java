package com.isc.edrak.pain;

/**
 * A core ruling on a pain was recorded ({@link PainContests#rule} by a person or a named domain actor, or
 * {@link PainContests#ruleOnHelixWeight} on Helix's weighing). Published inside the ruling's transaction; heard after
 * it commits. The agents that brought or heard the pain are told when it is ruled core (the owner, 30 November 2026).
 *
 * @param painRef     the pain ruled on
 * @param painVersion the version the ruling binds
 * @param core        what was ruled
 */
public record PainRuledCore(String painRef, long painVersion, boolean core) {
}
