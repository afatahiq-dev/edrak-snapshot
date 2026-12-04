package com.isc.edrak.api;

import com.isc.edrak.enrichment.HelixConnection;
import com.isc.edrak.security.CallerIdentityResolver;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Helix's card on the Connectors page (owner, 30 October 2026): where Helix is, which product, a hint of the key,
 * what it is allowed to do, how it has been answering, and a test that spends no credit. Read-only: the key and the
 * product are changed in the server's environment file. Thin on purpose: who may read and test, and what may be
 * shown of the key, are {@link HelixConnection}'s.
 */
@RestController
@RequestMapping("/api/v1/helix/connection")
public class HelixConnectionController {

    private final HelixConnection connection;
    private final CallerIdentityResolver callerResolver;

    public HelixConnectionController(HelixConnection connection, CallerIdentityResolver callerResolver) {
        this.connection = connection;
        this.callerResolver = callerResolver;
    }

    /** The card: configuration (never the key, only its hint), what Helix may do, and its last 24 hours. */
    @GetMapping
    @ApiResponse(responseCode = "200", description = "The connection as configured, and Helix's recent answers "
            + "from the wire. The key is never in it: only its first three characters and its length.")
    @ApiResponse(responseCode = "403", description = "Not a validator.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    public HelixConnection.View view() {
        return connection.view(callerResolver.current());
    }

    /** One GET of the key's organization's products: reachable, the status named, the product found. No run. */
    @PostMapping("/test")
    @ApiResponse(responseCode = "200", description = "How the test went, whether or not Helix answered: "
            + "REACHED, REFUSED (Helix's status named), UNREACHABLE or NOT_CONFIGURED. Audited; never starts a run.")
    @ApiResponse(responseCode = "403", description = "Not a person with validate.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    public HelixConnection.Test test() {
        return connection.test(callerResolver.current());
    }
}
