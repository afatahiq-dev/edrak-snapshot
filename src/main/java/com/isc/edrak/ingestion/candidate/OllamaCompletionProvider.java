package com.isc.edrak.ingestion.candidate;

import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A local model behind Ollama's {@code /api/chat}, answering under the
 * contract's schema as its {@code format}.
 *
 * <p>The candidate the residency question is most likely to end on: the
 * segments never leave the host. Temperature 0 and a fixed seed pin the
 * output for a given model file; thinking is switched off so the answer is
 * the document and nothing precedes it. The model's identity is the Ollama
 * tag, which a roster entry should pin to a digest-qualified tag rather
 * than a floating name.
 */
public class OllamaCompletionProvider implements CompletionProvider {

    private final HttpJson http;
    private final ExtractorProperties.Ollama settings;

    public OllamaCompletionProvider(HttpClient client, ObjectMapper json, ExtractorProperties.Ollama settings) {
        this.http = new HttpJson(client, json, settings.timeout());
        this.settings = settings;
    }

    @Override
    public String name() {
        return "ollama";
    }

    @Override
    public String model() {
        return settings.model();
    }

    @Override
    public String complete(String system, String user, String schemaName, Map<String, Object> schema) {
        var options = new LinkedHashMap<String, Object>();
        options.put("temperature", 0);
        options.put("seed", settings.seed());

        var body = new LinkedHashMap<String, Object>();
        body.put("model", settings.model());
        body.put("messages", List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", user)));
        body.put("format", schema);
        body.put("stream", false);
        body.put("think", false);
        body.put("options", options);

        var response = http.post(settings.baseUrl() + "/api/chat", Map.of(), body, "Ollama");
        if ("length".equals(response.path("done_reason").asString(""))) {
            throw new CandidateResponseException(
                    "The model's answer reached the output ceiling and was cut short; it is not accepted as an answer.");
        }
        var content = response.path("message").path("content");
        if (!content.isString()) {
            throw new CandidateResponseException("Ollama answered without a message.");
        }
        return content.stringValue();
    }
}
