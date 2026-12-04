package com.isc.edrak.enrichment;

import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.wire.WireTap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;

/**
 * "Test now" on the Connectors page (owner, 30 October 2026): whether Helix can be reached with the key EdrakQi
 * holds, without spending a credit.
 *
 * <p>One request, {@code GET {base}/api/products?limit=100} with the key: the list of products the key's
 * organization has. It starts no run, opens no thread and costs nothing; a run is the only thing Helix charges for,
 * and nothing here can start one — there is no POST in this class. What it tells: whether Helix answered at all,
 * its status named as {@link HelixAdvisorClient} names it (a wrong or expired key is 401, a key without an
 * organization 403), whether the configured product is among the organization's, and how long it took. It is sent
 * once and never retried: a test that quietly tried twice would report the second answer as the first.
 *
 * <p>A component of its own rather than a method of {@link HelixAdvisorClient}, because tests across the suite
 * replace the advisor with a fake by its {@link ExternalAdvisor} type and a test of the connection must still find
 * this. Its HTTP client is built as the advisor's is (the same connect timeout, no redirects) and its exchange is on
 * the wire the way the advisor's are: channel HTTP, OUTBOUND, endpoint {@value HelixAdvisorClient#WIRE_ENDPOINT},
 * named {@value #WIRE_NAME}. Never on it: the key (a header, and no header is recorded), the product id (only
 * whether it was found), and the organization's product list (only how many there were).
 */
@Component
public class HelixConnectionProbe {

    private static final Logger log = LoggerFactory.getLogger(HelixConnectionProbe.class);

    /** What the test is named on the wire, and how the Connectors page leaves it out of Helix's activity. */
    public static final String WIRE_NAME = "CONNECTION_TEST";
    /** The products asked for: one page, the most Helix gives in one. */
    static final int LIMIT = 100;
    static final String PATH = "/api/products?limit=" + LIMIT;
    /** The whole test, connection to answer: a person is waiting at the button. */
    static final Duration WITHIN = Duration.ofSeconds(15);

    private final HelixProperties properties;
    private final ObjectMapper json;
    private final HttpClient http;
    private final WireTap wire;

    @Autowired
    public HelixConnectionProbe(HelixProperties properties, ObjectMapper json, ObjectProvider<WireTap> wire) {
        this(properties, json, wire.getIfAvailable());
    }

    /** Tests hear it on {@code wire} (null: heard by nobody). */
    HelixConnectionProbe(HelixProperties properties, ObjectMapper json, WireTap wire) {
        this.properties = properties;
        this.json = json;
        this.wire = wire;
        this.http = HttpClient.newBuilder().connectTimeout(HelixAdvisorClient.CONNECT)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /**
     * How the test went.
     *
     * @param outcome       {@link Outcome}: what a person needs to know first
     * @param status        Helix's HTTP status; null when it never answered
     * @param statusText    the status named plainly, or why there was none; never the key
     * @param productFound  whether the configured product is among the organization's; null when Helix did not list them
     * @param productName   its name in Helix, when found
     * @param listed        how many products Helix listed
     * @param moreThanListed whether Helix may have more than it listed (it listed a whole page), so a product not
     *                      found may be on the next one
     * @param tookMs        from sending to the answer, in milliseconds; 0 when nothing was sent
     */
    public record Result(Outcome outcome, Integer status, String statusText, Boolean productFound, String productName,
                         int listed, boolean moreThanListed, long tookMs) {

        public boolean reachable() {
            return status != null;
        }
    }

    /**
     * REACHED: Helix answered 2xx with the list. REFUSED: Helix answered and said no (a 4xx or 5xx). UNREACHABLE:
     * no answer (connection refused, a timeout). NOT_CONFIGURED: nothing was sent, as the product id or key is not set.
     */
    public enum Outcome { REACHED, REFUSED, UNREACHABLE, NOT_CONFIGURED }

    /** Tests the connection for {@code caller}, whose act it is on the wire. Never throws for Helix's sake. */
    public Result test(CallerIdentity caller) {
        if (!properties.configured()) {
            return new Result(Outcome.NOT_CONFIGURED, null, properties.missing(), null, null, 0, false, 0);
        }
        var began = System.nanoTime();
        Result result;
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create(properties.baseUrl() + PATH))
                    .timeout(WITHIN)
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            result = read(response.statusCode(), response.body(), millisSince(began));
        } catch (IOException unreachable) {
            // The URL path only: the key is in a header, and a header is never logged.
            log.info("Helix could not be reached for a connection test at {}: {}", PATH,
                    unreachable.getClass().getSimpleName());
            result = new Result(Outcome.UNREACHABLE, null, unreachable instanceof HttpTimeoutException
                    ? "Helix did not answer within " + WITHIN.toSeconds() + " seconds."
                    : "Helix could not be reached at " + properties.baseUrl() + ".", null, null, 0, false,
                    millisSince(began));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            result = new Result(Outcome.UNREACHABLE, null, "The test was interrupted.", null, null, 0, false,
                    millisSince(began));
        } catch (RuntimeException badAddress) {
            // A base URL that is not a URL at all: said plainly, and the key was never sent.
            result = new Result(Outcome.UNREACHABLE, null, "The base URL is not one EdrakQi can call: "
                    + properties.baseUrl() + ".", null, null, 0, false, millisSince(began));
        }
        onTheWire(caller, result);
        return result;
    }

    private Result read(int status, String body, long tookMs) {
        if (status < 200 || status >= 300) {
            return new Result(Outcome.REFUSED, status, named(status), null, null, 0, false, tookMs);
        }
        var products = productsIn(body);
        if (products == null) {
            return new Result(Outcome.REACHED, status, "Helix answered " + status + ", but not with a list of "
                    + "products EdrakQi can read.", null, null, 0, false, tookMs);
        }
        String name = null;
        var found = false;
        for (var p : products) {
            var id = text(p, "id", "productId");
            if (properties.productId().equals(id)) {
                found = true;
                name = text(p, "name", "title");
                break;
            }
        }
        return new Result(Outcome.REACHED, status, "OK (" + status + ")", found, name, products.size(),
                products.size() >= LIMIT, tookMs);
    }

    /**
     * Helix's status in plain words, as the advisor names it; but a 404 here is not a product, run or thread
     * Helix does not know — the product list is not under a product — so it says the address is likely wrong.
     */
    static String named(int status) {
        return status == 404
                ? "Helix has no product list at this address (404): the base URL may be wrong."
                : HelixAdvisorClient.refusal(status);
    }

    /** The products, from a bare array or from the first of {@code products}, {@code data}, {@code items}. */
    private JsonNode productsIn(String body) {
        JsonNode node;
        try {
            node = body == null || body.isBlank() ? null : json.readTree(body);
        } catch (RuntimeException notJson) {
            return null;
        }
        if (node == null) {
            return null;
        }
        if (node.isArray()) {
            return node;
        }
        for (var field : new String[]{"products", "data", "items", "results"}) {
            if (node.path(field).isArray()) {
                return node.path(field);
            }
        }
        return null;
    }

    private static String text(JsonNode node, String... fields) {
        for (var f : fields) {
            var v = node.path(f);
            if (v.isString() || v.isNumber()) {
                return v.asString();
            }
        }
        return null;
    }

    private static long millisSince(long began) {
        return (System.nanoTime() - began) / 1_000_000L;
    }

    /** One row, never letting the recording affect the test (see {@link WireTap}). */
    private void onTheWire(CallerIdentity caller, Result result) {
        if (wire == null || !wire.enabled()) {
            return;
        }
        try {
            var request = new LinkedHashMap<String, Object>();
            request.put("advisor", HelixAdvisorClient.NAME);
            request.put("method", "GET");
            request.put("path", PATH);
            var answer = new LinkedHashMap<String, Object>();
            answer.put("outcome", result.outcome().name());
            if (result.productFound() != null) {
                answer.put("listed", result.listed());
                answer.put("productFound", result.productFound());
            }
            var outcome = result.outcome() == Outcome.REACHED ? WireTap.Outcome.ANSWERED
                    : result.status() != null && result.status() >= 400 && result.status() < 500
                    ? WireTap.Outcome.REFUSED : WireTap.Outcome.FAILED;
            wire.record(WireTap.Channel.HTTP, WireTap.Direction.OUTBOUND, WIRE_NAME, caller,
                    com.isc.edrak.session.OriginSession.current(), null, HelixAdvisorClient.WIRE_ENDPOINT, request,
                    json.writeValueAsString(answer), outcome,
                    result.outcome() == Outcome.REACHED ? null : result.statusText(), result.tookMs(),
                    result.status());
        } catch (RuntimeException notRecorded) {
            log.warn("The wire was not recorded for a Helix connection test: {}", notRecorded.getMessage());
        }
    }
}
