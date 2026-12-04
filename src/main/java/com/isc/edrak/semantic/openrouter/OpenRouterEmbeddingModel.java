package com.isc.edrak.semantic.openrouter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.isc.edrak.semantic.EmbeddingException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A managed embedding model through OpenRouter's OpenAI-compatible endpoint.
 *
 * <p>This is the delegate that replaced the sovereign composition, and the
 * reason is one measurement. BGE-M3 could not match across languages on its
 * own — recall@1 of 0.00, with the median <em>unrelated</em> pair at 0.585, a
 * noise floor above its own signal — so ADR-043 built a composition around it:
 * every text embedded twice, as written and as translated by an in-boundary
 * opus-mt service, and the two unit vectors averaged. That composition worked,
 * and it cost a second model in the request path which truncated silently at
 * 512 tokens, looped on some inputs, and put noise into three governed vectors.
 *
 * <p>Measured on this model, 6 October 2026: an English sentence and its Arabic
 * equivalent sit at 0.4622 and 0.6362, and an unrelated English/Arabic pair at
 * 0.0940. The separation is real without any translation step, so the
 * composition has nothing left to do and is parked rather than ported — which
 * removes the translator from the path entirely, and with it every fault it
 * carried.
 *
 * <p><strong>Text leaves the boundary here.</strong> See
 * {@link OpenRouterProperties} for what ruling R5 permits and what the egress
 * table binds this provider to.
 *
 * <p>Nothing in this class logs a text or a key — counts, sizes, dimensions and
 * durations only. An embedding log that echoed its input would be a second copy
 * of the corpus somewhere nobody classified, and the provider's own error
 * bodies are not attached to exceptions for the same reason: a 400 from an
 * OpenAI-compatible endpoint quotes the offending input back.
 */
public class OpenRouterEmbeddingModel implements EmbeddingModel {

    private static final Logger log = LoggerFactory.getLogger(OpenRouterEmbeddingModel.class);

    /**
     * How far from unit length a returned vector may be before it is rejected
     * rather than renormalised.
     *
     * <p>Measured across six texts in both scripts, from 5 to 1,008 characters:
     * 0.999735 to 1.000281, so this provider returns unit vectors already and
     * the renormalisation below is a no-op that costs one pass. One per cent is
     * wide enough never to fire on rounding and narrow enough that a genuinely
     * unnormalised model — a different model, substituted underneath — is
     * refused instead of quietly rescaled into looking correct.
     */
    private static final double FAR_FROM_UNIT = 0.01d;

    private final RestClient http;
    private final OpenRouterProperties properties;
    private final String model;
    private final AtomicBoolean saidWhoAnswered = new AtomicBoolean();

    /**
     * @param model the model id to ask for. Supplied by the configuration from
     *              {@code edrak.semantic.embedding.model}, which is also what
     *              the profile identity records, so the model asked for and the
     *              model named in the identity cannot drift apart
     */
    public OpenRouterEmbeddingModel(RestClient.Builder http, OpenRouterProperties properties, String model) {
        this.properties = properties;
        this.model = model;
        this.http = http.baseUrl(properties.endpoint()).build();
    }

    @Override
    public float[] embed(Document document) {
        return embed(List.of(document.getText())).getFirst();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        var vectors = embed(request.getInstructions());
        var out = new ArrayList<Embedding>(vectors.size());
        for (var i = 0; i < vectors.size(); i++) {
            out.add(new Embedding(vectors.get(i), i));
        }
        return new EmbeddingResponse(out);
    }

    /**
     * Embeds every text, in request-sized batches, in the caller's order.
     *
     * <p>Empty texts are not sent — the endpoint rejects them, and one blank
     * passage would otherwise fail whichever batch of a re-index it landed in —
     * but their place is kept, so a caller that passed n texts receives n
     * vectors and never reconciles indices itself.
     */
    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        var answers = new float[texts.size()][];
        var sendable = new ArrayList<Integer>(texts.size());
        for (var i = 0; i < texts.size(); i++) {
            var text = texts.get(i);
            if (text != null && !text.isBlank()) {
                sendable.add(i);
            }
        }
        var began = System.nanoTime();
        var requests = 0;
        for (var from = 0; from < sendable.size(); from += properties.batch()) {
            var window = sendable.subList(from, Math.min(from + properties.batch(), sendable.size()));
            var vectors = oneRequest(window.stream().map(texts::get).toList());
            for (var n = 0; n < window.size(); n++) {
                answers[window.get(n)] = vectors.get(n);
            }
            requests++;
        }
        var blank = texts.size() - sendable.size();
        var out = new ArrayList<float[]>(texts.size());
        for (var i = 0; i < texts.size(); i++) {
            // A blank text gets a zero vector rather than an absent one: the
            // caller asked for n and gets n, and a zero vector matches nothing,
            // which is the honest answer for a passage with no words. Said out
            // loud at WARN, not DEBUG, because an object that reached the index
            // with no text is a composition fault upstream, and a zero vector
            // is indistinguishable from a working one in every later report.
            out.add(answers[i] == null ? new float[properties.dimensions()] : answers[i]);
        }
        if (blank > 0) {
            log.warn("{} of {} text(s) were blank and were not embedded; they carry a zero vector, "
                    + "which matches nothing. A blank composed text is a fault above this adapter.",
                    blank, texts.size());
        }
        log.debug("Embedded {} of {} text(s) in {} request(s), {} ms, {} dimensions",
                sendable.size(), texts.size(), requests,
                (System.nanoTime() - began) / 1_000_000L, properties.dimensions());
        return out;
    }

    /**
     * One request, with the retry policy the provider's failure modes ask for.
     *
     * <p>A rate limit or a server fault is worth waiting out; a rejected key or
     * a disallowed model is not, and will be refused again however long one
     * waits. A connection-level failure is also retried, which is a deliberate
     * widening of the original specification's "429 and 5xx only": a reset
     * socket on the way to a managed provider is the commonest transient there
     * is, and a re-index that abandons 58 objects because one TCP connection
     * failed has turned a blip into an outage.
     */
    private List<float[]> oneRequest(List<String> batch) {
        RuntimeException last = null;
        for (var attempt = 1; attempt <= properties.attempts(); attempt++) {
            try {
                return parse(http.post()
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        // Only model and input. No dimensions, input_type or
                        // encoding_format: each would be a perception the
                        // profile identity does not record.
                        .body(Map.of("model", model, "input", batch))
                        .retrieve()
                        .body(Map.class), batch.size());
            } catch (HttpStatusCodeException refused) {
                var status = refused.getStatusCode();
                // The provider's body is NOT attached. An OpenAI-compatible
                // 400 quotes the offending input, so a stack trace carrying it
                // would copy governed text into the log this class exists not
                // to write.
                if (!worthRetrying(status)) {
                    throw new EmbeddingException(said(status));
                }
                last = new EmbeddingException(said(status));
                if (attempt < properties.attempts()) {
                    waitBefore(attempt + 1, retryAfter(refused));
                }
            } catch (RestClientException unreachable) {
                // Deliberately broad. A gateway in front of the provider
                // answers 200 with an HTML error page often enough, and that
                // arrives as UnknownContentTypeException — neither a status
                // exception nor a connection failure. Caught narrowly it would
                // escape this class as something no caller handles.
                last = new EmbeddingException("The embedding provider could not be reached or "
                        + "answered something that is not an embedding response ("
                        + unreachable.getClass().getSimpleName() + ").");
                if (attempt < properties.attempts()) {
                    waitBefore(attempt + 1, null);
                }
            }
        }
        throw last == null
                ? new EmbeddingException("The embedding provider returned nothing usable.") : last;
    }

    private static boolean worthRetrying(HttpStatusCode status) {
        return status.value() == 429 || status.is5xxServerError();
    }

    /**
     * What it refused, in the operator's terms and without the key.
     *
     * <p>401 and 403 are the two an operator actually meets and they are
     * different: the first says the key is wrong, the second that the key is
     * right and does not allow this model. Saying which saves the hour
     * otherwise spent re-issuing a key that was never the problem.
     */
    private String said(HttpStatusCode status) {
        return switch (status.value()) {
            case 401 -> "The embedding provider rejected the credential (401). "
                    + "OPENROUTER_EMBEDDING_API_KEY is missing, expired or malformed.";
            case 403 -> "The embedding provider refused the model (403). The key is accepted but "
                    + "does not allow " + model + "; this adapter asks for no other.";
            case 404 -> "The embedding provider has no embeddings endpoint at this address (404). "
                    + "Note that " + model + " is not listed in OpenRouter's /models response, so "
                    + "this capability is undocumented and could be withdrawn.";
            case 400 -> "The embedding provider rejected the request (400). The body carries only "
                    + "model and input by design.";
            case 429 -> "The embedding provider rate-limited the request (429).";
            default -> "The embedding provider answered " + status.value() + ".";
        };
    }

    private static Duration retryAfter(HttpStatusCodeException refused) {
        var header = refused.getResponseHeaders() == null ? null
                : refused.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            return Duration.ofSeconds(Long.parseLong(header.trim()));
        } catch (NumberFormatException notSeconds) {
            // Retry-After may be an HTTP date. Backing off by the schedule is
            // better than parsing a second format to save one request.
            return null;
        }
    }

    /**
     * Exponential with jitter, and the provider's own figure when it gives one.
     *
     * <p>Jitter on both paths. A re-index runs many batches, and without it
     * every batch rate-limited at the same moment retries at the same moment —
     * including the ones that were handed an identical {@code Retry-After},
     * which is the case where the collision is certain rather than likely.
     */
    private void waitBefore(int attempt, Duration asked) {
        var base = asked != null ? asked.toMillis() : (long) (Math.pow(2, attempt - 1) * 500L);
        var backoff = base + ThreadLocalRandom.current().nextLong(250L);
        try {
            Thread.sleep(Math.min(backoff, Duration.ofSeconds(30).toMillis()));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException("Interrupted while waiting to retry the embedding provider.", stopped);
        }
    }

    /**
     * Reads the answer by {@code index}, never by arrival order, and checks
     * what answered before it believes any of it.
     */
    @SuppressWarnings("unchecked")
    private List<float[]> parse(Map<String, Object> answer, int expected) {
        if (answer == null || !(answer.get("data") instanceof List<?> data)) {
            throw new EmbeddingException("The embedding provider returned no data array.");
        }
        requireTheModelAskedFor(answer);
        if (data.size() != expected) {
            throw new EmbeddingException("The embedding provider returned " + data.size()
                    + " embedding(s) for " + expected + " text(s).");
        }
        var byIndex = new float[expected][];
        for (var entry : data) {
            if (!(entry instanceof Map<?, ?> row)) {
                throw new EmbeddingException("The embedding provider returned a malformed data entry.");
            }
            var at = row.get("index") instanceof Number n ? n.intValue() : -1;
            if (at < 0 || at >= expected) {
                throw new EmbeddingException("The embedding provider returned index " + at
                        + " for a batch of " + expected + ".");
            }
            if (!(row.get("embedding") instanceof List<?> numbers)) {
                throw new EmbeddingException(
                        "The embedding provider returned no embedding at index " + at + ".");
            }
            if (byIndex[at] != null) {
                throw new EmbeddingException(
                        "The embedding provider returned index " + at + " twice.");
            }
            byIndex[at] = vectorOf(numbers, at);
        }
        return List.of(byIndex);
    }

    /**
     * That the answer came from the model that was asked for.
     *
     * <p>The id travels in two forms: a request names {@code openai/…} because
     * OpenRouter routes by owner, and the response names the bare model because
     * the upstream provider does not know it was routed. So this compares the
     * last segment of each, which is the part that identifies the perception —
     * an equality check on the whole string would refuse every correct call.
     *
     * <p>Checked at all because a router silently serving a different model is
     * exactly the failure ADR-030 was written against: every stored vector
     * would move while {@code projectionCompatibilityId()} went on claiming the
     * old one, and no consistency check could see it.
     */
    private void requireTheModelAskedFor(Map<String, Object> answer) {
        var answered = answer.get("model") instanceof String s ? s : null;
        if (answered == null || answered.isBlank()) {
            throw new EmbeddingException("The embedding provider did not say which model answered. "
                    + "A vector whose model is unknown cannot be stored under a profile identity "
                    + "that names one.");
        }
        if (!bare(answered).equals(bare(model))) {
            throw new EmbeddingException(("The embedding provider answered with %s when %s was "
                    + "asked for. Every stored vector would move while the profile identity went "
                    + "on naming the old model, which no consistency check can detect.")
                    .formatted(answered, model));
        }
        if (saidWhoAnswered.compareAndSet(false, true)) {
            log.info("Embeddings served by {} via {} as {} ({} dimensions). Text leaves the "
                            + "boundary on this path (ruling R5).",
                    answer.get("provider") instanceof String p ? p : "an unnamed provider",
                    properties.endpoint(), answered, properties.dimensions());
        }
    }

    private static String bare(String id) {
        var slash = id.lastIndexOf('/');
        return (slash < 0 ? id : id.substring(slash + 1)).trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * A vector, checked for width, type and finiteness, then renormalised.
     *
     * <p>Each check is here because the alternative is a stored vector nobody
     * can trust: a JSON number that is not a number would otherwise escape as a
     * {@code ClassCastException} rather than an {@code EmbeddingException} and
     * fail a re-index with the wrong diagnosis; a NaN poisons every cosine it
     * is ever compared against and the comparison simply returns false rather
     * than raising; and a width change is a silent invalidation of the index.
     */
    private float[] vectorOf(List<?> numbers, int at) {
        if (numbers.size() != properties.dimensions()) {
            throw new EmbeddingException("The embedding provider returned " + numbers.size()
                    + " dimensions at index " + at + "; " + model + " is " + properties.dimensions()
                    + ". A model change underneath would silently invalidate every stored vector.");
        }
        var vector = new float[numbers.size()];
        var sumOfSquares = 0.0d;
        for (var i = 0; i < numbers.size(); i++) {
            if (!(numbers.get(i) instanceof Number n)) {
                throw new EmbeddingException("The embedding provider returned a non-numeric value "
                        + "at position " + i + " of index " + at + ".");
            }
            var value = n.floatValue();
            if (!Float.isFinite(value)) {
                throw new EmbeddingException("The embedding provider returned " + value
                        + " at position " + i + " of index " + at + ". A non-finite component "
                        + "poisons every comparison the vector is ever part of, silently.");
            }
            vector[i] = value;
            sumOfSquares += (double) value * value;
        }
        var length = Math.sqrt(sumOfSquares);
        if (length == 0.0d) {
            throw new EmbeddingException("The embedding provider returned a zero vector at index "
                    + at + " for a text that is not blank.");
        }
        if (Math.abs(length - 1.0d) > FAR_FROM_UNIT) {
            throw new EmbeddingException(("The embedding provider returned a vector of length "
                    + "%.6f at index %d. This model returns unit vectors; one that does not is a "
                    + "different model, and rescaling it would hide that.").formatted(length, at));
        }
        // Renormalised rather than assumed. The house records whether a profile
        // is normalised and refuses a profile that describes the index wrongly,
        // and the stored vector should be exactly what that claim says it is.
        for (var i = 0; i < vector.length; i++) {
            vector[i] = (float) (vector[i] / length);
        }
        return vector;
    }

    @Override
    public int dimensions() {
        return properties.dimensions();
    }
}
