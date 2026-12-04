package com.isc.edrak.semantic.openrouter;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * A managed embedding provider reached through OpenRouter's OpenAI-compatible
 * embeddings endpoint.
 *
 * <p><strong>Text leaves the boundary on this path.</strong> Ruling R5 permits
 * a managed provider for pilot and non-sensitive workloads and keeps the
 * sovereign path as the target for restricted data, and the egress table of
 * {@code docs/production/environment-contract.md} binds the provider to the
 * classification of what it receives: recall questions, and the composed text
 * of every projected object at projection time. Nothing above
 * {@code INTERNAL} may travel here until Compliance sets the ceiling.
 *
 * <p>Two processors, not one. The key is not a bring-your-own-key arrangement
 * — {@code is_byok} is false — so OpenRouter routes to the upstream provider on
 * its own account, and both hold the text for the duration of the call. The
 * model asked for and the provider that answered are both recorded on every
 * response and checked, because a provider substituted underneath would move
 * every stored vector while the profile identity went on claiming otherwise
 * (ADR-030).
 *
 * @param endpoint  the embeddings endpoint; defaulted rather than required so
 *                  a gateway or a region-pinned host can be put in front
 *                  without a code change
 * @param apiKey    read from {@code OPENROUTER_EMBEDDING_API_KEY} and never
 *                  logged, printed or committed — see {@link #toString()}
 * @param batch     texts per request, so one slow request cannot hold a whole
 *                  re-index
 * @param timeout   per request; the recall breaker bounds how many calls pay it
 * @param attempts  total tries, not retries, and capped: 429 and 5xx are
 *                  retried with exponential backoff and jitter and
 *                  {@code Retry-After} honoured; 400, 401 and 403 fail at once,
 *                  because a rejected key or a disallowed model will be
 *                  rejected again however long one waits
 * @param dimensions what the configured model returns. Checked against every
 *                  response rather than trusted: a silent dimension change is
 *                  a silent invalidation of the whole index
 */
@ConfigurationProperties(prefix = "edrak.semantic.openrouter")
public record OpenRouterProperties(
        String endpoint,
        String apiKey,
        int batch,
        Duration timeout,
        int attempts,
        int dimensions) {

    /** OpenRouter's own endpoint, used when none is configured. */
    public static final String DEFAULT_ENDPOINT = "https://openrouter.ai/api/v1/embeddings";

    /**
     * What {@code openai/text-embedding-3-large} returns natively.
     *
     * <p>The model also supports Matryoshka truncation through a
     * {@code dimensions} request field, and this adapter deliberately does not
     * send one: a truncated vector is a different perception of the same text,
     * so it would belong in the profile identity, and asking for the native
     * width keeps one fewer thing able to drift. Configure
     * {@code edrak.semantic.openrouter.dimensions} only to follow a model that
     * genuinely returns something else.
     */
    public static final int NATIVE_DIMENSIONS = 3072;

    /** Beyond this a retry loop is a denial of service against the provider and ourselves. */
    private static final int MOST_ATTEMPTS = 5;

    /** Beyond this one slow request holds a whole re-index. */
    private static final int MOST_PER_BATCH = 64;

    public OpenRouterProperties {
        endpoint = endpoint == null || endpoint.isBlank() ? DEFAULT_ENDPOINT : endpoint.strip();
        // Stripped, because a key pasted into an env file or a keychain entry
        // arrives with a newline often enough that an unexplained 401 is the
        // usual first symptom of this migration.
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.strip();
        batch = batch <= 0 ? MOST_PER_BATCH : Math.min(batch, MOST_PER_BATCH);
        timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
        attempts = attempts <= 0 ? 3 : Math.min(attempts, MOST_ATTEMPTS);
        dimensions = dimensions <= 0 ? NATIVE_DIMENSIONS : dimensions;
    }

    /**
     * Everything except the key.
     *
     * <p>A record's generated {@code toString} prints every component, and this
     * one is a credential. Spring prints configuration properties on a binding
     * failure and a developer prints them by reflex, so the generated form is
     * replaced rather than trusted not to be called.
     */
    @Override
    public String toString() {
        return "OpenRouterProperties[endpoint=%s, apiKey=%s, batch=%d, timeout=%s, attempts=%d, dimensions=%d]"
                .formatted(endpoint, apiKey == null ? "<unset>" : "<redacted>",
                        batch, timeout, attempts, dimensions);
    }
}
