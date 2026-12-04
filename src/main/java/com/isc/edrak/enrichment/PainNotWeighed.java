package com.isc.edrak.enrichment;

/**
 * An outside agent was asked to weigh a pain (PAIN_WEIGHT) and the ask failed on its side: it refused, did not finish,
 * or answered without weighing. Published after the failure was recorded, outside any transaction.
 *
 * <p>23 November 2026: Helix had refused every ask since 12 November ("Helix's product is not set up yet"), and
 * Labeeb and Nawaar, told by {@code edrak.propose_pain} that a weighing "arrives later", were never told it would not.
 * The session that brought the pain is told now ({@code PAIN_NOT_WEIGHED},
 * {@link com.isc.edrak.session.intervention.PainWeighedRelay}), and EdrakQi asks again once Helix answers again
 * ({@link PainWeighings#refusedAgain}).
 *
 * @param request     the failed request's {@code ENR-…}
 * @param advisor     the outside agent asked (Helix)
 * @param painRef     the pain, {@code PAIN-…}
 * @param painVersion the version asked about
 * @param why         the failure as recorded on the request
 */
public record PainNotWeighed(String request, String advisor, String painRef, long painVersion, String why) {
}
