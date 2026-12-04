package com.isc.edrak.ecosystem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Tokens for the MCP servers EdrakQi signs in to as an OAuth 2.0 client (client credentials grant, RFC 6749 section
 * 4.4; owner, 22 November 2026: a capability team hands over an MCP endpoint, a client id, a client secret and a token
 * URL, and EdrakQi fetches the token itself).
 *
 * <p>A token is asked for when one is needed, kept in memory only, and asked for again a minute before it expires, or
 * at once when the client, its secret or its token URL changes. It is never stored, logged or returned by any API.
 *
 * <p>The client authenticates with HTTP Basic, which every authorization server must accept (RFC 6749 section
 * 2.3.1). A server that refuses it with 400 or 401 is asked once more with the id and secret in the form body, which
 * many servers expect instead.
 */
@Component
public class OAuthClientTokens {

    private static final Logger log = LoggerFactory.getLogger(OAuthClientTokens.class);
    /** Asked for again this long before it expires, so a call never starts with a token about to lapse. */
    static final Duration EARLY = Duration.ofSeconds(60);
    /** How long a token that does not say is taken to last. */
    static final Duration UNSAID = Duration.ofMinutes(5);
    private static final Duration PATIENCE = Duration.ofSeconds(15);

    /** A token in hand, for which client, until when. */
    private record Held(String token, Instant until, String client) {
    }

    private final ConcurrentHashMap<UUID, Held> held = new ConcurrentHashMap<>();
    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock;
    private final boolean allowLoopback;

    @org.springframework.beans.factory.annotation.Autowired
    public OAuthClientTokens(Clock clock,
                             @Value("${edrak.console.mcps.allow-loopback:false}") boolean allowLoopback) {
        this(clock, allowLoopback, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    OAuthClientTokens(Clock clock, boolean allowLoopback, HttpClient http) {
        this.clock = clock;
        this.allowLoopback = allowLoopback;
        this.http = http;
    }

    /** A token URL EdrakQi may send a client secret to: https (http only where loopback is allowed: tests). */
    public String checkTokenUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("The OAuth token URL is required.");
        }
        URI uri;
        try {
            uri = URI.create(raw.strip());
        } catch (IllegalArgumentException bad) {
            throw new IllegalArgumentException("Not a URL: " + raw.strip());
        }
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        var host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        if (host.isBlank()) {
            throw new IllegalArgumentException("The OAuth token URL needs a host.");
        }
        var loopback = host.equals("localhost") || host.startsWith("127.") || host.equals("::1") || host.equals("[::1]");
        if (loopback && !allowLoopback) {
            throw new IllegalArgumentException("A loopback token URL is refused.");
        }
        if (!scheme.equals("https") && !(scheme.equals("http") && allowLoopback)) {
            throw new IllegalArgumentException("The OAuth token URL must be https: the client secret travels to it.");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("The OAuth token URL must not carry a user or password.");
        }
        return uri.toString();
    }

    /**
     * What a Microsoft Entra (Azure AD) v2.0 token URL needs and EdrakQi cannot guess: the scope, the server's
     * application ID URI followed by {@code /.default} (22 November 2026: Gini's token URL refused a client saved
     * without one, AADSTS90014, and the message pointed at the client id and secret instead).
     */
    static final String ENTRA_SCOPE = "Microsoft's token URL needs a scope: the MCP server's application ID URI "
            + "followed by /.default, for example api://<application ID>/.default. Ask the capability team for it "
            + "(\"the scope or Application ID URI for client credentials\") and put it in the Scope field.";

    /** A Microsoft Entra v2.0 token URL, which refuses the client credentials grant without a scope. */
    static boolean entraV2(String tokenUrl) {
        if (tokenUrl == null) {
            return false;
        }
        try {
            var uri = URI.create(tokenUrl.strip());
            var host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
            var path = uri.getPath() == null ? "" : uri.getPath().toLowerCase();
            return (host.equals("login.microsoftonline.com") || host.equals("login.microsoft.com")
                    || host.endsWith(".microsoftonline.us") || host.endsWith(".chinacloudapi.cn"))
                    && path.contains("/oauth2/v2.0/token");
        } catch (IllegalArgumentException bad) {
            return false;
        }
    }

    /** A scope where the token URL is known to need one: refused before anything is saved or asked. */
    public void checkScope(String tokenUrl, String scope) {
        if ((scope == null || scope.isBlank()) && entraV2(tokenUrl)) {
            throw new IllegalArgumentException(ENTRA_SCOPE);
        }
    }

    /** A token for this endpoint's client: the one held, or a new one from its token URL. */
    public String token(UUID endpoint, McpEndpoint.OAuth client, String secret) {
        if (client == null || client.tokenUrl() == null || client.clientId() == null) {
            throw new IllegalStateException("No OAuth client is set for this MCP: set its token URL, client id and "
                    + "secret on the MCPs page.");
        }
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("No client secret is kept for this MCP: set it on the MCPs page.");
        }
        if ((client.scope() == null || client.scope().isBlank()) && entraV2(client.tokenUrl())) {
            throw new IllegalStateException(ENTRA_SCOPE);
        }
        var who = fingerprint(client, secret);
        var now = clock.instant();
        var have = held.get(endpoint);
        if (have != null && have.client().equals(who) && now.isBefore(have.until().minus(EARLY))) {
            return have.token();
        }
        var fetched = fetch(client, secret, now);
        held.put(endpoint, new Held(fetched.token(), fetched.until(), who));
        return fetched.token();
    }

    /** Forget the token held for an endpoint: its client changed, or it was refused. */
    public void forget(UUID endpoint) {
        held.remove(endpoint);
    }

    private record Fetched(String token, Instant until) {
    }

    private Fetched fetch(McpEndpoint.OAuth client, String secret, Instant now) {
        var url = checkTokenUrl(client.tokenUrl());
        var form = new LinkedHashMap<String, String>();
        form.put("grant_type", "client_credentials");
        if (client.scope() != null && !client.scope().isBlank()) {
            form.put("scope", client.scope().strip());
        }
        if (client.audience() != null && !client.audience().isBlank()) {
            form.put("audience", client.audience().strip());
        }
        var basic = Base64.getEncoder().encodeToString((encode(client.clientId()) + ":" + encode(secret))
                .getBytes(StandardCharsets.UTF_8));
        var answer = post(url, form, "Basic " + basic);
        if (answer.statusCode() == 400 || answer.statusCode() == 401) {
            var inBody = new LinkedHashMap<>(form);
            inBody.put("client_id", client.clientId());
            inBody.put("client_secret", secret);
            var second = post(url, inBody, null);
            if (second.statusCode() / 100 == 2) {
                answer = second;
            } else {
                throw refused(url, second, client);
            }
        }
        if (answer.statusCode() / 100 != 2) {
            throw refused(url, answer, client);
        }
        JsonNode body;
        try {
            body = json.readTree(answer.body());
        } catch (RuntimeException notJson) {
            throw new IllegalStateException("The token URL " + url + " answered without JSON (HTTP "
                    + answer.statusCode() + ").");
        }
        var token = body.path("access_token").asString("");
        if (token.isBlank()) {
            throw new IllegalStateException("The token URL " + url + " answered without an access_token.");
        }
        var type = body.path("token_type").asString("Bearer");
        if (!type.isBlank() && !type.equalsIgnoreCase("bearer")) {
            throw new IllegalStateException("The token URL " + url + " issued a " + type + " token; EdrakQi presents "
                    + "bearer tokens only.");
        }
        var lasts = body.path("expires_in").asLong(0);
        var until = now.plus(lasts > 0 ? Duration.ofSeconds(lasts) : UNSAID);
        log.info("OAuth: a token for client {} from {}, good for {} s", client.clientId(), url,
                Duration.between(now, until).toSeconds());
        return new Fetched(token, until);
    }

    private HttpResponse<String> post(String url, Map<String, String> form, String authorization) {
        var body = form.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(PATIENCE)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .header("User-Agent", McpDirectoryService.USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException failed) {
            throw new IllegalStateException("Could not reach the token URL " + url + ": " + failed.getMessage(), failed);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stopped while asking the token URL " + url + " for a token.", stopped);
        }
    }

    /**
     * What the server said, its standard error code and description only: never the request. The advice follows the
     * error: a missing or refused scope is not a wrong secret.
     */
    private IllegalStateException refused(String url, HttpResponse<String> answer, McpEndpoint.OAuth client) {
        var error = "";
        var description = "";
        try {
            var body = json.readTree(answer.body());
            error = body.path("error").asString("");
            description = body.path("error_description").asString("");
        } catch (RuntimeException notJson) {
            // a body that is not JSON is not repeated: it may be anything
        }
        var said = error + (description.isBlank() ? "" : (error.isBlank() ? "" : ": ")
                + (description.length() > 200 ? description.substring(0, 200) + "…" : description));
        return new IllegalStateException("The token URL " + url + " refused client " + client.clientId() + " (HTTP "
                + answer.statusCode() + (said.isBlank() ? "" : ", " + said) + "). " + advice(error, description, client, url));
    }

    /** What to do about a refusal, by what the server said. */
    static String advice(String error, String description, McpEndpoint.OAuth client, String url) {
        var e = error == null ? "" : error.toLowerCase();
        var d = description == null ? "" : description.toLowerCase();
        var noScope = client.scope() == null || client.scope().isBlank();
        if (e.equals("invalid_scope") || d.contains("aadsts90014") || d.contains("aadsts70011")
                || (d.contains("scope") && (d.contains("missing") || d.contains("invalid") || d.contains("required")))) {
            if (entraV2(url)) {
                return noScope ? ENTRA_SCOPE : "Microsoft refused the scope " + client.scope().strip() + ": it must be "
                        + "the MCP server's application ID URI followed by /.default, for example "
                        + "api://<application ID>/.default. Check it with the capability team.";
            }
            return noScope ? "The token URL needs a scope: ask the capability team which scope this client asks for, "
                    + "and put it in the Scope field." : "The token URL refused the scope " + client.scope().strip()
                    + ": check it with the capability team.";
        }
        if (e.equals("invalid_client") || e.equals("unauthorized_client") || d.contains("aadsts7000215")
                || d.contains("aadsts700016")) {
            return "Check the client id and the secret.";
        }
        return "Check the client id, the secret" + (noScope ? "" : " and the scope") + ".";
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Which client and secret a held token was issued to, without keeping the secret. */
    private static String fingerprint(McpEndpoint.OAuth client, String secret) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest((client.tokenUrl() + "\n" + client.clientId() + "\n"
                    + secret + "\n" + client.scope() + "\n" + client.audience()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
