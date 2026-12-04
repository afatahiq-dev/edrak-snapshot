package com.isc.edrak.semantic.bilingual;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Bilingual composition over any embedding provider (an A1 candidate
 * definition, not a change to recall): every text is embedded together
 * with its translation into the other language and the two vectors are
 * averaged, so a vector no longer says which language it was written in.
 *
 * @param enabled            off by default; on, the candidate identity changes
 * @param translatorEndpoint the in-boundary translation service ({@code translation-service/})
 * @param translatorToken    its bearer, from the environment only
 * @param weight             the translation's share of the average (0.5 = equal; 0 = off in effect)
 * @param timeout            per translation call
 * @param expectedEnArRevision the pinned revision of the en→ar model the service must report (ADR-043: the
 *                           translation models are part of the provider's identity); null accepts what is reported — development only
 * @param expectedArEnRevision the same for ar→en
 */
@ConfigurationProperties(prefix = "edrak.semantic.bilingual")
public record BilingualProperties(boolean enabled, String translatorEndpoint, String translatorToken,
                                  Double weight, Duration timeout,
                                  String expectedEnArRevision, String expectedArEnRevision) {

    public BilingualProperties {
        translatorEndpoint = translatorEndpoint == null || translatorEndpoint.isBlank() ? null : translatorEndpoint.strip();
        translatorToken = translatorToken == null || translatorToken.isBlank() ? null : translatorToken.strip();
        expectedEnArRevision = expectedEnArRevision == null || expectedEnArRevision.isBlank() ? null : expectedEnArRevision.strip();
        expectedArEnRevision = expectedArEnRevision == null || expectedArEnRevision.isBlank() ? null : expectedArEnRevision.strip();
        weight = weight == null ? 0.5 : Math.max(0.0, Math.min(1.0, weight));
        timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
    }
}
