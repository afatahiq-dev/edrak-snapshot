package com.isc.edrak.pain;

import java.time.Instant;

/**
 * A pain an agent brought that is not on the pain list (ADR-069), published by
 * {@link PainIntake} when it proposes it as a new pain. The hook where an
 * external advisor is asked to weigh it — whether similar pains are reported
 * elsewhere, how important it is, whether it is real and core — and nothing
 * more: whatever the advisor answers is a suggestion on the pain, never its
 * confirmation.
 *
 * <p>An application event, published inside the proposing transaction. A
 * listener that reaches outside should use
 * {@code @TransactionalEventListener} (after commit), so a proposal that rolls
 * back is never weighed.
 *
 * @param painRef           the new pain, {@code PAIN-########}
 * @param version           its version, 1
 * @param areaCode          the governed area it was filed in
 * @param statement         the person's words, verbatim
 * @param statementLanguage BCP-47 tag of the statement
 * @param experienceRef     the experience it was met in, as the agent named it; null when none
 * @param relationType      how it was met there (FELT_IN, FELT_LEAVING, FELT_ENTERING); null when no experience
 * @param relationshipRef   the proposed edge, {@code PREL-########}; null when none
 * @param sessionRef        the session the words were said in
 * @param agentId           the agent that brought it
 * @param proposedBy        the credential subject that proposed it
 * @param bestSimilarity    the closest pain on the list scored this (0 when the list was empty)
 * @param occurredAt        when it was proposed
 */
public record PainNotOnList(String painRef, long version, String areaCode, String statement,
                            String statementLanguage, String experienceRef, String relationType,
                            String relationshipRef, String sessionRef, String agentId, String proposedBy,
                            double bestSimilarity, Instant occurredAt) {
}
