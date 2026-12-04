package com.isc.edrak.semantic;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The query-embedding cache's dials ({@link QueryEmbeddingCache}).
 *
 * <p>A record of its own rather than three more components on
 * {@link EmbeddingProperties}: that record is the profile's configuration and
 * is constructed by hand across the suite, and nothing here changes a vector,
 * so nothing here belongs in what a profile is built from.
 *
 * @param enabled    whether the real adapter is wrapped at all. On unless a
 *                   deployment says otherwise; off hands every caller the bare
 *                   adapter, exactly as before the cache existed
 * @param maxEntries how many distinct questions are held at once. A recall
 *                   asks the same question two or three times within a second
 *                   or so; this only has to outlast the concurrency, not make
 *                   a memory of what was asked
 * @param ttl        how long a vector is reused. Short on purpose: it
 *                   collapses the repeated asks inside one recall and its
 *                   immediate neighbours (MCP's second recall, a session's
 *                   intervention), and is far too short to matter if a hosted
 *                   provider re-tunes a model in place
 */
@ConfigurationProperties(prefix = "edrak.semantic.embedding.query-cache")
public record QueryEmbeddingCacheProperties(Boolean enabled, int maxEntries, Duration ttl) {

    public QueryEmbeddingCacheProperties {
        enabled = enabled == null || enabled;
        maxEntries = maxEntries <= 0 ? 256 : maxEntries;
        ttl = ttl == null || ttl.isNegative() || ttl.isZero() ? Duration.ofSeconds(60) : ttl;
    }

    /** What a deployment that says nothing gets. */
    public static QueryEmbeddingCacheProperties defaults() {
        return new QueryEmbeddingCacheProperties(null, 0, null);
    }
}
