package com.isc.edrak.negotiation;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The negotiation's settings (fix 4, ADR-074). Configuration, not governed text.
 *
 * @param customerAgent the agent that faces the people who met the pain, when no agent observed it
 *                      ({@code EDRAK_NEGOTIATION_CUSTOMER_AGENT}, default the builder agent, {@code labeeb})
 * @param domainAgent   the agent that holds the domain's experts, when none has a session in the pain's area
 *                      ({@code EDRAK_NEGOTIATION_DOMAIN_AGENT}, default {@code nawaar}); it hears on its next
 *                      session, even while it is not connected
 * @param maxRounds     after this many rounds the negotiation expires instead of revising again, so two agents
 *                      cannot counter each other for ever ({@code EDRAK_NEGOTIATION_MAX_ROUNDS}, default 8)
 * @param expireAfter   an open negotiation nobody has moved for this long expires
 *                      ({@code EDRAK_NEGOTIATION_EXPIRE_AFTER}, default 30 days)
 * @param domainWait    how long a negotiation waits for a party no session of which has heard it — the domain
 *                      party above all, while Nawaar is not connected — before the parties present go on without
 *                      it ({@code EDRAK_NEGOTIATION_DOMAIN_WAIT}, default 3 days). The same wait holds for an absent
 *                      customer party. A party with no session in the area ever is absent from the start
 */
@ConfigurationProperties(prefix = "edrak.negotiation")
public record NegotiationProperties(String customerAgent, String domainAgent, Integer maxRounds,
                                    Duration expireAfter, Duration domainWait) {

    public NegotiationProperties {
        customerAgent = customerAgent == null || customerAgent.isBlank() ? "labeeb" : customerAgent.strip();
        domainAgent = domainAgent == null || domainAgent.isBlank() ? "nawaar" : domainAgent.strip();
        maxRounds = maxRounds == null || maxRounds < 1 ? 8 : maxRounds;
        expireAfter = expireAfter == null || expireAfter.isNegative() || expireAfter.isZero()
                ? Duration.ofDays(30) : expireAfter;
        domainWait = domainWait == null || domainWait.isNegative() || domainWait.isZero()
                ? Duration.ofDays(3) : domainWait;
    }
}
