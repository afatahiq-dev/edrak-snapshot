package com.isc.edrak.pain;

import com.isc.edrak.enrichment.PainWeighed;

/**
 * Helix's weighing of a pain has been acted on (ADR-103 amendment 1): published by {@link HelixConfirmsPains} after it
 * confirmed and ruled the pain, or found nothing to do, on its own thread and outside any transaction — so whoever
 * tells the agent ({@code PainWeighedRelay}) reads the pain as it now stands. Published for every weighing, whether
 * the ruling is on or not.
 *
 * @param weighed the weighing, as recorded
 * @param outcome what came of it
 */
public record HelixWeighingSettled(PainWeighed weighed, HelixConfirmsPains.Outcome outcome) {
}
