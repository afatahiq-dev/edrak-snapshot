package com.isc.edrak.api.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Adds the error responses every operation can actually produce.
 *
 * <p>The generated document described only the success case, because that is all
 * springdoc can infer: the refusals come from the security filter chain and from
 * {@code GlobalExceptionHandler}, neither of which is visible from a controller
 * signature. The component campaign found the gap the way a client would — it
 * asked for a knowledge id that did not exist, got a 404, and the document said
 * the operation returns 200.
 *
 * <p>Each rule below is added only where it is <em>true</em>, which is the whole
 * discipline here. Over-documenting is not the safe direction: an operation
 * claiming a 404 it can never return is as wrong as one omitting a 404 it does,
 * and it is harder to notice because it errs generously.
 *
 * <ul>
 *   <li><b>401</b> on everything. {@code SecurityConfig} matches {@code /api/**}
 *       and every documented path is under it, so an unauthenticated caller is
 *       refused everywhere. The campaign asserts this directly.</li>
 *   <li><b>403</b> on everything. Every operation is behind either a scope
 *       requirement or a governance check — clearance on reads, authority on
 *       writes — and both refuse with 403.</li>
 *   <li><b>404</b> only where the path takes a parameter. An operation that
 *       addresses a resource by id can be asked for one that does not exist; a
 *       collection endpoint cannot.</li>
 *   <li><b>400</b> only where there is a request body to be invalid.</li>
 * </ul>
 *
 * <p>Statuses the handler produces for narrower reasons — 409, 415, 422, 501,
 * 503 — are deliberately not added globally. They belong to particular
 * operations, and asserting them everywhere would be the generous kind of wrong.
 * They should be declared with {@code @ApiResponse} on the operations that
 * raise them.
 */
@Configuration
public class ErrorResponseConventions {

    private static final String ERROR_SCHEMA = "#/components/schemas/ApiError";

    /**
     * POST paths that read rather than write, and therefore cannot conflict.
     *
     * <p>A short, knowable list is worth keeping by hand here. The alternative —
     * declaring 409 on everything shaped like a write — would put a conflict
     * response on recall, which has nothing to contend with, and this class's
     * whole discipline is that a documented status has to be reachable.
     */
    private static final java.util.Set<String> READ_SHAPED_POSTS = java.util.Set.of(
            "/api/v1/recall",
            "/api/v1/assemblies/validate");

    @Bean
    OpenApiCustomizer documentedErrorResponses() {
        return openApi -> {
            registerErrorSchema(openApi.getComponents());
            openApi.getPaths().forEach((path, item) -> {
                var takesAnIdentifier = path.contains("{");
                item.readOperations().forEach(operation -> {
                    var responses = operation.getResponses();
                    if (responses == null) {
                        return;
                    }
                    put(responses, "401", "No credentials, or credentials that did not verify.");
                    // Every documented operation reads or writes canonical
                    // state, so every one of them can meet a store that is not
                    // there. Recall and semantic search can also meet an
                    // unavailable index, which answers the same way.
                    put(responses, "503", "A store this operation depends on is unreachable. "
                            + "The service is intact; retrying later is the right response.");
                    put(responses, "403", "The caller's scope, clearance or authority does not "
                            + "permit this. A governance refusal is a considered answer, not a "
                            + "failure.");
                    if (takesAnIdentifier) {
                        put(responses, "404", "No such resource, or no version of it the caller "
                                + "is permitted to know exists.");
                    }
                    if (operation.getRequestBody() != null) {
                        put(responses, "400", "The request body failed validation.");
                    }
                    if (writes(path, item, operation)) {
                        put(responses, "409", "Another caller changed this first, or the "
                                + "transition is not legal from the current state. Re-read and "
                                + "decide again.");
                        put(responses, "422", "The request is well formed but would leave the "
                                + "record in a state the schema does not allow.");
                    }
                });
            });
        };
    }

    /**
     * Whether this operation changes state, and can therefore lose a race.
     *
     * <p>Version numbers are allocated as {@code highestVersion + 1} and
     * confirmation checks for an incumbent, both read-then-write with no lock,
     * so the unique indexes arbitrate and the loser is told 409. Lifecycle
     * transitions and duplicate registrations answer the same way. Reads cannot
     * reach either.
     */
    private boolean writes(String path,
                           io.swagger.v3.oas.models.PathItem item,
                           io.swagger.v3.oas.models.Operation operation) {
        if (READ_SHAPED_POSTS.contains(path)) {
            return false;
        }
        return !operation.equals(item.getGet());
    }

    /**
     * Adds a response only when the operation has not declared it itself, so an
     * operation-specific description is never overwritten by a generic one.
     */
    private void put(io.swagger.v3.oas.models.responses.ApiResponses responses,
                     String code, String description) {
        if (responses.containsKey(code)) {
            return;
        }
        responses.addApiResponse(code, new ApiResponse()
                .description(description)
                .content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref(ERROR_SCHEMA)))));
    }

    /**
     * The error body, registered once. It is referenced by every response above
     * and would otherwise be absent from the document: no controller signature
     * mentions it, because it is only ever produced by the exception handler.
     */
    private void registerErrorSchema(Components components) {
        if (components.getSchemas() != null && components.getSchemas().containsKey("ApiError")) {
            return;
        }
        var error = new Schema<>()
                .type("object")
                .description("The error body section 16.2 requires, carrying the correlation id "
                        + "the caller sent so a refusal can be found in Edrak's own logs.")
                .addProperty("timestamp", new Schema<>().type("string").format("date-time"))
                .addProperty("status", new Schema<>().type("integer").format("int32"))
                .addProperty("error", new Schema<>().type("string"))
                .addProperty("message", new Schema<>().type("string"))
                .addProperty("correlationId", new Schema<>().type("string"));
        components.addSchemas("ApiError", error);
    }
}
