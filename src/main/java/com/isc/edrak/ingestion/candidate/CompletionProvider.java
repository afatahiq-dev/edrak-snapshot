package com.isc.edrak.ingestion.candidate;

import java.util.Map;

/**
 * One model behind {@link LlmCognitiveExtractor}: the provider-specific way of
 * asking for a JSON document that matches a schema.
 *
 * <p>The extractor owns the prompt, the schema and every check on the answer;
 * the provider owns only the wire. That split is what lets one candidate
 * differ from another in nothing but the model, which is the C1 protocol:
 * "nothing changed between candidates but the extractor".
 *
 * <p>Implementations must be deterministic where the API allows (temperature
 * 0, a fixed seed) and must never retry with a different prompt. A transport
 * retry that resends the same request is acceptable; anything that would make
 * two runs of the same document ask a different question is not.
 */
public interface CompletionProvider {

    /** The provider's short name, e.g. {@code anthropic}; part of the candidate's method. */
    String name();

    /** The exact model identifier the provider calls; part of the candidate's version. */
    String model();

    /**
     * Asks the model for a single JSON object matching {@code schema}.
     *
     * @param system     the fixed instruction
     * @param user       the rendered request: segments as data, then the ask
     * @param schemaName a short identifier for the schema, for APIs that name it
     * @param schema     a JSON Schema (draft 2020-12 subset) with an object root
     * @return the model's text, expected to be the JSON document and nothing else
     * @throws CandidateCallException     when the call itself fails
     * @throws CandidateResponseException when the model did not answer (refusal,
     *                                    truncation) — a contract failure, not a transport one
     */
    String complete(String system, String user, String schemaName, Map<String, Object> schema);
}
