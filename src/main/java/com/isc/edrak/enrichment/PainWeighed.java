package com.isc.edrak.enrichment;

import java.util.Map;

/**
 * An outside agent weighed a pain (PAIN_WEIGHT, ADR-053 amendment 2) and the
 * weight was recorded as a suggestion on it. Published inside the transaction
 * that recorded it, so listeners hear it after that commit — a weighing that
 * rolled back tells nobody.
 *
 * <p>Fix 3: the agent session that brought the pain is told
 * ({@code PAIN_WEIGHED}, {@link com.isc.edrak.session.intervention.PainWeighedRelay}).
 * Nothing here is ISC's knowledge: the weight is the advisor's view, PROPOSED
 * at 0.5, and the pain's state is exactly what it was.
 *
 * @param request     the request's {@code ENR-…}
 * @param advisor     the outside agent that answered (Helix)
 * @param painRef     the pain weighed, {@code PAIN-…}
 * @param painVersion the version weighed
 * @param weight      the judgements as the suggestion row keeps them (reportedWorldwide, importance, real, core,
 *                    similarPains, reasoning, state, confidence)
 */
public record PainWeighed(String request, String advisor, String painRef, long painVersion,
                          Map<String, Object> weight) {
}
