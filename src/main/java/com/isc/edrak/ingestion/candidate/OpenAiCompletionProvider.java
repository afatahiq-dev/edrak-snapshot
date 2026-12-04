package com.isc.edrak.ingestion.candidate;

import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An OpenAI model over Chat Completions, answering under a strict JSON
 * schema response format.
 *
 * <p>{@code strict: true} makes the API constrain decoding to the schema; the
 * contract's schema was written to what strict mode accepts (every property
 * required, no free-form objects). Temperature 0 and a fixed seed are the
 * determinism the API offers; a reasoning model refuses the temperature, and
 * the roster entry for such a model sets it to none.
 *
 * <p>A {@code finish_reason} of {@code length} or a {@code refusal} in the
 * message is refused here for the same reason as on every provider: a
 * partial or absent document is not an answer to be parsed.
 */
public class OpenAiCompletionProvider implements CompletionProvider {

    private final HttpJson http;
    private final ExtractorProperties.OpenAi settings;

    public OpenAiCompletionProvider(HttpClient client, ObjectMapper json, ExtractorProperties.OpenAi settings) {
        this.http = new HttpJson(client, json, settings.timeout());
        this.settings = settings;
    }

    @Override
    public String name() {
        return "openai";
    }

    @Override
    public String model() {
        return settings.model();
    }

    @Override
    public String complete(String system, String user, String schemaName, Map<String, Object> schema) {
        var jsonSchema = new LinkedHashMap<String, Object>();
        jsonSchema.put("name", schemaName);
        jsonSchema.put("strict", true);
        jsonSchema.put("schema", schema);

        var body = new LinkedHashMap<String, Object>();
        body.put("model", settings.model());
        body.put("messages", List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", user)));
        body.put("response_format", Map.of("type", "json_schema", "json_schema", jsonSchema));
        if (settings.temperature() != null) {
            body.put("temperature", settings.temperature());
        }
        if (settings.seed() != null) {
            body.put("seed", settings.seed());
        }

        var response = http.post(settings.baseUrl() + "/chat/completions",
                Map.of("Authorization", "Bearer " + settings.apiKey()), body, "OpenAI");
        var choice = response.path("choices").path(0);
        if (choice.isMissingNode()) {
            throw new CandidateResponseException("OpenAI answered without a choice.");
        }
        var message = choice.path("message");
        if (message.path("refusal").isString()) {
            throw new CandidateResponseException("The model declined to read the document: "
                    + message.path("refusal").stringValue());
        }
        if ("length".equals(choice.path("finish_reason").asString(""))) {
            throw new CandidateResponseException(
                    "The model's answer reached the output ceiling and was cut short; it is not accepted as an answer.");
        }
        return message.path("content").asString("");
    }
}
