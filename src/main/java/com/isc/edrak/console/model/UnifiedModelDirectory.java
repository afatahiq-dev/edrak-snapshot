package com.isc.edrak.console.model;

import com.anthropic.core.ObjectMappers;
import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * What an endpoint serves, asked of the endpoint itself.
 *
 * <p>An address and a bearer are usually all anyone is given; the model id is
 * the endpoint's to say. Every OpenAI-compatible server answers {@code GET
 * /models} with what it will accept, so the console asks rather than making a
 * person chase it. Nothing is stored by asking.
 */
public final class UnifiedModelDirectory {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    private UnifiedModelDirectory() {
    }

    /** The model ids the endpoint says it serves, in the order it lists them. */
    public static List<String> list(String baseUrl, String bearer) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("Give the endpoint's address first.");
        }
        var root = baseUrl.strip().replaceAll("/+$", "");
        var builder = HttpRequest.newBuilder(URI.create(root + "/models"))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json")
                .GET();
        var token = com.isc.edrak.ecosystem.Bearer.clean(bearer).token();
        if (!token.isEmpty()) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response;
        try {
            response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("The endpoint did not answer at " + root + "/models: " + failure.getMessage());
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new IllegalStateException("The endpoint refused the bearer (" + response.statusCode()
                    + "). Check the token, or ask for one that may list models.");
        }
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("The endpoint answered " + response.statusCode() + " at " + root
                    + "/models. It may not list its models; ask whoever runs it for the model id and type it in.");
        }
        JsonNode body;
        try {
            body = ObjectMappers.jsonMapper().readTree(response.body());
        } catch (RuntimeException | com.fasterxml.jackson.core.JacksonException unreadable) {
            throw new IllegalStateException("The endpoint answered something that is not JSON at " + root + "/models.");
        }
        var ids = new ArrayList<String>();
        // The OpenAI shape is {"data":[{"id":…}]}; a few servers answer a bare
        // array, or name the list "models". All three are read.
        var list = body.has("data") ? body.get("data") : body.has("models") ? body.get("models") : body;
        if (list != null && list.isArray()) {
            for (var item : list) {
                var id = item.isTextual() ? item.asText()
                        : item.path("id").isTextual() ? item.path("id").asText()
                        : item.path("name").asText("");
                if (!id.isBlank() && !ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) {
            throw new IllegalStateException("The endpoint listed no models at " + root
                    + "/models. Ask whoever runs it for the model id and type it in.");
        }
        return ids.size() > 50 ? ids.subList(0, 50) : ids;
    }
}
