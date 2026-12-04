package com.isc.edrak.ingestion.candidate;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * One JSON POST for the providers that speak plain HTTP.
 *
 * <p>{@code java.net.http} rather than a Spring AI starter, because the
 * starters for OpenAI and Ollama live under Maven profiles that are not on
 * the default classpath (a provider is a decision before it is a
 * dependency), and because a candidate's request must be exactly what the
 * roster says it is — a small client that sends one body is easier to pin
 * than a framework that composes one.
 *
 * <p>One attempt. A failed call is reported as such; the ingestion job's own
 * retry, if any, resends the same request. Nothing here rewrites the ask.
 */
final class HttpJson {

    private final HttpClient http;
    private final ObjectMapper json;
    private final Duration timeout;

    HttpJson(HttpClient http, ObjectMapper json, Duration timeout) {
        this.http = http;
        this.json = json;
        this.timeout = timeout;
    }

    JsonNode post(String url, Map<String, String> headers, Object body, String who) {
        return post(url, headers, body, who, null);
    }

    /**
     * The same, telling {@code heard} the HTTP status and body as soon as an
     * answer arrives, whatever its status — before it is judged. For the one
     * caller that is an agent rather than a model provider
     * ({@link RemoteCognitiveExtractor}), so the wire can keep what was said.
     */
    JsonNode post(String url, Map<String, String> headers, Object body, String who,
                  java.util.function.BiConsumer<Integer, String> heard) {
        String payload;
        try {
            payload = json.writeValueAsString(body);
        } catch (JacksonException impossible) {
            throw new IllegalStateException("The request to " + who + " could not be serialised.", impossible);
        }
        var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        headers.forEach(request::header);
        HttpResponse<String> response;
        try {
            response = http.send(request.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new CandidateCallException("The call to " + who + " failed: " + failure.getMessage(), failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CandidateCallException("The call to " + who + " was interrupted.", interrupted);
        }
        if (heard != null) {
            heard.accept(response.statusCode(), response.body());
        }
        if (response.statusCode() / 100 != 2) {
            var detail = response.body() == null ? "" : response.body();
            throw new CandidateCallException(who + " answered HTTP " + response.statusCode() + ": "
                    + (detail.length() > 300 ? detail.substring(0, 300) + "…" : detail));
        }
        try {
            return json.readTree(response.body());
        } catch (JacksonException notJson) {
            throw new CandidateResponseException(who + " answered with a body that is not JSON.", notJson);
        }
    }
}
