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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Helix over its advisor API (v2, the routes behind {@code @helixcanvas/mcp-advisor}; a key made in Helix under
 * Settings → MCP, older keys are refused): start a run with the message, follow its stream until it is finished.
 *
 * <p>Threads. Helix keeps what was said in a thread as context, and a thread belongs to the key that started it.
 * {@link #ask(String, String)} starts a new thread; {@link #ask(String, String, String)} continues one that
 * {@link HelixThreads} keeps for a single subject — an experience or a pain, never a person or a conversation
 * (ADR-053 amendment 4) — so Helix remembers what it suggested about that subject and what EdrakQi told it people
 * did with it. No quoted evidence, person key or session is in any thread; what is there is the subject as recorded
 * (a confirmed pain's statement may be in a person's wording, as PAIN_WEIGHT has always sent it). A thread Helix no
 * longer has (a 404 on a run in it, or a run that failed {@code thread-gone}) is replaced by a new one within the
 * same ask. The title is not sent: v2 runs have none; it names the ask on the wire.
 *
 * <p>What is taken: the {@code answer} of the run's {@code finished} event when its outcome is {@code completed}.
 * {@code progress} events carry the whole answer so far and are not joined. A stream that ends before
 * {@code finished} is followed by polling the run; a run still going at {@link #WHOLE_CALL} is stopped, so it does
 * not hold one of the organization's three running asks. Helix asking back is its answer, the questions as
 * text (taken, so feedback is not sent twice; no answer reader can read it); a product not yet set up is said plainly. The answer is capped at {@link #ANSWER_BYTES} (the record keeps no more).
 *
 * <p>Failing plainly. Helix's own refusals — a wrong or expired key (401), a key with no organization or without
 * the permission (403), no credits (402), an unknown product, run or thread (404), three asks already running (429),
 * no AI provider on its side (503) — are named as such and never retried: asking again at once changes none of them.
 * A connection that could not be made or timed out is tried once more, after {@link #RETRY_AFTER}. Helix busy with
 * a run (409) is asked again after a pause while the ask's patience lasts, and EdrakQi starts one run at a time. The key is sent in the {@code Authorization} header and appears nowhere else: not
 * in a log line, not in a failure, not in the record.
 *
 * <p>On the wire (ADR-073). Every ask that reaches Helix is one row on
 * {@link WireTap}: channel HTTP, OUTBOUND, endpoint {@value #WIRE_ENDPOINT},
 * named by the enrichment kind ({@link AskedFor}) and by the {@code ENR-} request
 * or {@code HFB-} feedback item it is for. The request side holds each
 * leg as it was sent — method, path, body, status — the stream's frame count,
 * the run and how it finished; the answer side is the run's answer, which is
 * what Helix said. Three things are never on it: the key (a header, and no header
 * is recorded), the product id (withheld from the path and the body, for the
 * reason {@link HelixProperties} gives it no default), and anything recorded
 * when nothing was sent — an unconfigured instance asks nobody.
 */
@Component
public class HelixAdvisorClient implements ExternalAdvisor {

    private static final Logger log = LoggerFactory.getLogger(HelixAdvisorClient.class);

    static final String NAME = "Helix";
    static final String CHANNEL = "advisor/runs";
    /** The answer the record keeps: 64 KB of UTF-8. */
    static final int ANSWER_BYTES = 64 * 1024;
    static final Duration CONNECT = Duration.ofSeconds(10);
    /**
     * How long one ask may take, run started to answer. Helix: "answers can take a minute or more" (v2 handoff,
     * 22 October 2026). Every ask is in the background, so five minutes holds up no person.
     */
    static final Duration WHOLE_CALL = Duration.ofMinutes(5);
    static final Duration RETRY_AFTER = Duration.ofSeconds(2);

    /**
     * One run at a time (the owner, 28 November 2026: "fix the pain asks too, one at a time"). Helix answers one run of a
     * product at a time and refuses the rest with 409 while it is busy, for a new conversation too: on 27 November 99
     * asks were refused so, and on 28 November nine of ten pain weighings started in the same second. Every ask from
     * EdrakQi — pains, domains, personas, repairs, feedback — waits here for its turn, at most {@link #wholeCall}; its
     * own patience begins when its turn comes.
     */
    private final java.util.concurrent.Semaphore turn = new java.util.concurrent.Semaphore(1, true);
    /** How often a run is polled when its stream ended before it finished. */
    static final Duration POLL_EVERY = Duration.ofSeconds(2);
    /** How long stopping a run that ran past the deadline may take. */
    static final Duration STOP_WITHIN = Duration.ofSeconds(10);
    /** The endpoint name Helix's exchanges are recorded under on the wire. */
    static final String WIRE_ENDPOINT = "helix";
    /** What stands in for the product id on the wire. */
    static final String PRODUCT_WITHHELD = "{product}";

    private final HelixProperties properties;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Duration wholeCall;
    private final Duration retryAfter;
    private final WireTap wire;

    @Autowired
    public HelixAdvisorClient(HelixProperties properties, ObjectMapper json, ObjectProvider<WireTap> wire) {
        this(properties, json, WHOLE_CALL, RETRY_AFTER, wire.getIfAvailable());
    }

    /** Tests shorten the patience; nothing else differs. */
    HelixAdvisorClient(HelixProperties properties, ObjectMapper json, Duration wholeCall, Duration retryAfter) {
        this(properties, json, wholeCall, retryAfter, null);
    }

    /** The same, heard on {@code wire} (null: heard by nobody). */
    HelixAdvisorClient(HelixProperties properties, ObjectMapper json, Duration wholeCall, Duration retryAfter,
                       WireTap wire) {
        this.wire = wire;
        this.properties = properties;
        this.json = json;
        this.wholeCall = wholeCall;
        this.retryAfter = retryAfter;
        this.http = HttpClient.newBuilder().connectTimeout(CONNECT)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public Readiness readiness() {
        return properties.configured() ? new Readiness(true, null) : new Readiness(false, properties.missing());
    }

    @Override
    public AdvisorAnswer ask(String title, String message) {
        return ask(null, title, message);
    }

    @Override
    public AdvisorAnswer ask(String continuing, String title, String message) {
        if (!properties.configured()) {
            return AdvisorAnswer.failed(properties.missing(), null);
        }
        try {
            if (!turn.tryAcquire(wholeCall.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                log.info("A Helix ask waited {} for its turn and was not sent.", wholeCall);
                return AdvisorAnswer.failed(BUSY, continuing);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return AdvisorAnswer.failed("The request to Helix was interrupted.", continuing);
        }
        try {
            return askInTurn(continuing, title, message);
        } finally {
            turn.release();
        }
    }

    /** The ask itself, once no other run of EdrakQi's is going. */
    private AdvisorAnswer askInTurn(String continuing, String title, String message) {
        var heard = new Heard(title, System.nanoTime());
        var deadline = heard.began + wholeCall.toNanos();
        AdvisorAnswer answer = null;
        var thread = continuing == null || continuing.isBlank() ? null : continuing;
        heard.threadId = thread;
        heard.continued = thread != null;
        try {
            for (var attempt = 0; ; attempt++) {
                Run run;
                try {
                    run = start(thread, message, deadline, heard);
                } catch (Refused refused) {
                    if (thread != null && refused.threadUnknown && attempt == 0) {
                        thread = renewed(thread, heard);
                        continue;
                    }
                    if (BUSY.equals(refused.getMessage()) && waitedWhileBusy(deadline)) {
                        // Busy with a run EdrakQi no longer waits for (one past its deadline goes on in Helix):
                        // asked again after a pause, within this ask's patience. Not a thread attempt.
                        attempt--;
                        continue;
                    }
                    return answer = AdvisorAnswer.failed(refused.getMessage(), thread);
                }
                try {
                    return answer = AdvisorAnswer.answered(follow(run, deadline, heard), run.threadId());
                } catch (Refused refused) {
                    if (thread != null && refused.threadUnknown && attempt == 0) {
                        thread = renewed(thread, heard);
                        continue;
                    }
                    return answer = AdvisorAnswer.failed(refused.getMessage(), run.threadId());
                }
            }
        } finally {
            onTheWire(heard, answer);
        }
    }

    /** Waits {@link #busyPause()} when there is time for it and another start; false when there is not. */
    private boolean waitedWhileBusy(long deadline) {
        var pause = busyPause();
        if (System.nanoTime() + pause.toNanos() * 2 >= deadline) {
            return false;
        }
        try {
            Thread.sleep(pause.toMillis());
            return true;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** How long a busy Helix is left before the run is started again: five times the connection retry (10 s). */
    private Duration busyPause() {
        return retryAfter.multipliedBy(5);
    }

    /** Helix no longer has the thread (404, or a run that failed thread-gone): a new one, within the same ask. */
    private static String renewed(String thread, Heard heard) {
        log.info("Helix no longer has thread {}; a new one is started.", thread);
        heard.continued = false;
        heard.threadId = null;
        return null;
    }

    /** A run Helix started, and the thread it runs in. */
    private record Run(String runId, String threadId) {
    }

    /**
     * POST /api/advisor/{product}/runs with {@code {message, threadId?}}; 202 {@code {runId, threadId}}. Without a
     * thread Helix starts a new conversation; with one it continues it, with what was said there as context.
     */
    private Run start(String threadId, String message, long deadline, Heard heard) {
        var sent = new LinkedHashMap<String, Object>();
        sent.put("message", message);
        if (threadId != null) {
            sent.put("threadId", threadId);
        }
        var leg = heard.leg("POST", "/api/advisor/" + PRODUCT_WITHHELD + "/runs", sent);
        var request = request(URI.create(runs()), json.writeValueAsString(sent), deadline)
                .header("Accept", "application/json").build();
        var response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), deadline, leg);
        leg.put("status", response.statusCode());
        heard.status = response.statusCode();
        if (response.statusCode() == 404 && threadId != null) {
            throw new Refused("Helix does not have this thread.", true);
        }
        requireSuccess(response.statusCode());
        JsonNode node;
        try {
            node = json.readTree(response.body());
        } catch (RuntimeException unreadable) {
            throw new Refused("Helix started no run: its answer was not JSON.");
        }
        var runId = idOf(node.path("runId"));
        var thread = idOf(node.path("threadId"));
        leg.put("runId", runId);
        leg.put("threadId", thread);
        if (runId == null) {
            throw new Refused("Helix started no run: its answer named no run id.");
        }
        heard.runId = runId;
        heard.threadId = thread == null ? threadId : thread;
        return new Run(runId, heard.threadId);
    }

    private static String idOf(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || node.isContainer()) {
            return null;
        }
        var id = node.asString().strip();
        return id.isEmpty() ? null : id;
    }

    /**
     * The run's answer: GET .../runs/{run}/stream, read as SSE until its {@code finished} event. A stream that ends
     * without one is followed by polling GET .../runs/{run}, as Helix keeps the run going when nobody listens. A run
     * still going at the deadline is stopped, so it holds none of the organization's three running asks.
     */
    private String follow(Run run, long deadline, Heard heard) {
        var finished = stream(run, deadline, heard);
        if (finished == null) {
            finished = poll(run, deadline, heard);
        }
        if (finished == null) {
            stop(run, heard);
            throw new Refused("Helix did not finish answering within " + wholeCall.toSeconds() + " seconds.");
        }
        return answerOf(finished, heard);
    }

    /** The {@code finished} event, or null when the stream ended or stalled before it. */
    private JsonNode stream(Run run, long deadline, Heard heard) {
        var path = "/" + segment(run.runId()) + "/stream";
        var leg = heard.leg("GET", "/api/advisor/" + PRODUCT_WITHHELD + "/runs" + path, null);
        var request = get(URI.create(runs() + path), deadline).header("Accept", "text/event-stream").build();
        var response = send(request, HttpResponse.BodyHandlers.ofInputStream(), deadline, leg);
        leg.put("status", response.statusCode());
        heard.status = response.statusCode();
        try (var body = response.body()) {
            requireSuccess(response.statusCode());
            return read(body, deadline, leg);
        } catch (IOException closing) {
            return null;
        }
    }

    /**
     * Reads {@code data:} lines, one JSON object each, until {@code finished}. A {@code progress} event carries the
     * whole answer so far, so nothing is joined; every other line is ignored. A stall past the deadline closes the
     * stream from a timer, which ends the read.
     */
    private JsonNode read(InputStream body, long deadline, Map<String, Object> leg) {
        var remaining = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
        var stopper = CompletableFuture.runAsync(() -> closeQuietly(body),
                CompletableFuture.delayedExecutor(remaining, TimeUnit.MILLISECONDS));
        var frames = 0;
        var ended = "closed";
        try (var lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                frames++;
                var node = jsonOf(line.substring(5).strip());
                if (node != null && "finished".equals(node.path("type").asString(""))) {
                    ended = "finished";
                    return node;
                }
            }
            return null;
        } catch (IOException stalled) {
            ended = "stalled";
            return null;
        } finally {
            stopper.cancel(false);
            leg.put("frames", frames);
            leg.put("ended", ended);
        }
    }

    /** GET .../runs/{run} every {@link #POLL_EVERY} until it is finished; null at the deadline. */
    private JsonNode poll(Run run, long deadline, Heard heard) {
        var path = "/" + segment(run.runId());
        var leg = heard.leg("GET", "/api/advisor/" + PRODUCT_WITHHELD + "/runs" + path, null);
        var polls = 0;
        while (System.nanoTime() + POLL_EVERY.toNanos() < deadline) {
            try {
                Thread.sleep(polls == 0 ? 0 : POLL_EVERY.toMillis());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return null;
            }
            polls++;
            leg.put("polls", polls);
            var response = send(get(URI.create(runs() + path), deadline).header("Accept", "application/json").build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), deadline, leg);
            leg.put("status", response.statusCode());
            heard.status = response.statusCode();
            requireSuccess(response.statusCode());
            var node = jsonOf(response.body());
            if (node != null && "finished".equals(node.path("status").asString(""))) {
                return node;
            }
        }
        return null;
    }

    /** POST .../runs/{run}/stop, once and never minding the answer: Helix keeps what it has written. */
    private void stop(Run run, Heard heard) {
        var path = "/" + segment(run.runId()) + "/stop";
        var leg = heard.leg("POST", "/api/advisor/" + PRODUCT_WITHHELD + "/runs" + path, null);
        try {
            var response = http.send(request(URI.create(runs() + path), "{}", System.nanoTime() + STOP_WITHIN.toNanos())
                    .header("Accept", "application/json").build(), HttpResponse.BodyHandlers.discarding());
            leg.put("status", response.statusCode());
        } catch (IOException unreachable) {
            leg.put("status", null);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * What a finished run said. Only a {@code completed} run with an answer is an answer: an incomplete one is not
     * the whole of what was asked for, and an answer reader cannot read half of it. Helix asking back is answered
     * with its questions; needing its product finished is said plainly; a run that failed thread-gone lets the ask
     * start a new thread.
     */
    private String answerOf(JsonNode finished, Heard heard) {
        var outcome = finished.path("outcome").asString("");
        var failure = finished.path("failure").isString() ? finished.path("failure").asString() : null;
        var text = finished.path("answer").isString() ? finished.path("answer").asString() : "";
        var asked = finished.path("questions").isArray() && !finished.path("questions").isEmpty();
        var setup = finished.path("setup").isObject();
        heard.outcome = outcome;
        heard.failure = failure;
        heard.askedBack = asked;
        if ("thread-gone".equals(failure)) {
            throw new Refused("Helix no longer has this thread.", true);
        }
        if ("completed".equals(outcome) && !text.isBlank()) {
            if (text.getBytes(StandardCharsets.UTF_8).length > ANSWER_BYTES) {
                log.info("Helix's answer passed {} bytes and was cut there.", ANSWER_BYTES);
                text = fitting(text, ANSWER_BYTES);
            }
            return text;
        }
        if ("completed".equals(outcome) && asked) {
            // Helix took the message and asked back: an answer, though not one an answer reader can use. Feedback,
            // which needs only to be taken, is then not sent into the thread again.
            return fitting("Helix asked back: " + json.writeValueAsString(finished.path("questions")), ANSWER_BYTES);
        }
        if (setup && !"limit-reached".equals(outcome)) {
            // A run Helix stopped at its own limit may still carry the product's setup: the limit is what ended it.
            throw new Refused("Helix's product is not set up yet; it is finished in Helix itself.");
        }
        if (failure == null && "limit-reached".equals(outcome)) {
            throw new Refused("Helix is limiting EdrakQi's asks (limit-reached).");
        }
        if (failure != null) {
            throw new Refused(switch (failure) {
                case "out-of-credits" -> NO_CREDITS;
                case "rate-limited", "over-user-cap" -> "Helix is limiting EdrakQi's asks (" + failure + ").";
                case "provider-unavailable" -> "Helix is not configured on its side (no AI provider).";
                default -> "Helix's run failed: " + failure + ".";
            });
        }
        throw new Refused(outcome.isEmpty() ? "Helix answered with no text."
                : "Helix's run ended " + outcome + " without a whole answer.");
    }

    private JsonNode jsonOf(String text) {
        try {
            return text == null || text.isBlank() ? null : json.readTree(text);
        } catch (RuntimeException notJson) {
            return null;
        }
    }

    private String runs() {
        return properties.baseUrl() + "/api/advisor/" + segment(properties.productId()) + "/runs";
    }

    /** The longest prefix of the words that fits in so many UTF-8 bytes, never splitting a character. */
    static String fitting(String words, int bytes) {
        var out = new StringBuilder();
        var used = 0;
        for (var i = 0; i < words.length(); ) {
            var cp = words.codePointAt(i);
            var size = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (used + size > bytes) {
                break;
            }
            out.appendCodePoint(cp);
            used += size;
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    private HttpRequest.Builder request(URI uri, String body, long deadline) {
        return HttpRequest.newBuilder(uri)
                .timeout(remaining(deadline))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + properties.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    }

    private HttpRequest.Builder get(URI uri, long deadline) {
        return HttpRequest.newBuilder(uri)
                .timeout(remaining(deadline))
                .header("Authorization", "Bearer " + properties.apiKey())
                .GET();
    }

    /**
     * Sends once, and once more after {@link #retryAfter} only when the
     * connection itself failed. An HTTP answer, whatever its status, is an
     * answer and is never sent again.
     */
    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler, long deadline,
                                     Map<String, Object> leg) {
        IOException last = null;
        for (var attempt = 1; attempt <= 2; attempt++) {
            leg.put("attempts", attempt);
            if (attempt == 2) {
                if (System.nanoTime() + retryAfter.toNanos() >= deadline) {
                    break;
                }
                try {
                    Thread.sleep(retryAfter.toMillis());
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                return http.send(HttpRequest.newBuilder(request, (name, value) -> true)
                        .timeout(remaining(deadline)).build(), handler);
            } catch (IOException unreachable) {
                last = unreachable;
                // The URL path only: the key is in a header, and a header is never logged.
                log.info("Helix could not be reached at {} (attempt {} of 2): {}", request.uri().getPath(),
                        attempt, unreachable.getClass().getSimpleName());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new Refused("The request to Helix was interrupted.");
            }
        }
        throw new Refused("Helix could not be reached"
                + (last instanceof java.net.http.HttpTimeoutException ? ": it did not answer in time." : "."));
    }

    private static void requireSuccess(int status) {
        if (status >= 200 && status < 300) {
            return;
        }
        throw new Refused(refusal(status));
    }

    /**
     * Helix's 409: a run is still going. Seen on production for a new conversation too (28 November 2026: seven domain
     * asks started in the same second, one answered, six refused), so it means Helix is busy, not only this thread. An
     * ask is started again while its patience lasts; one that waited its whole patience for its turn fails so too.
     */
    public static final String BUSY = "Helix is still answering in this thread.";

    /**
     * Helix's 402, or a run that failed out-of-credits: the account must be topped up in Helix. Seen on production from
     * 2 December 2026 23:50 UTC. Nothing about the ask was wrong, so an ask that met it is not counted as a try.
     */
    public static final String NO_CREDITS = "Helix account has no credits.";

    /** Helix's refusal by its status, in plain words; the Connectors page's test names them the same way. */
    static String refusal(int status) {
        return switch (status) {
            case 401 -> "Helix refused the key: it is wrong, revoked or expired (keys last 90 days).";
            case 403 -> "Helix refused the key: it has no organization, or lacks the permission.";
            case 402 -> NO_CREDITS;
            case 404 -> "Helix does not know this product, run or thread in the key's organization.";
            case 409 -> BUSY;
            case 429 -> "Helix already has three asks running for this organization.";
            case 503 -> "Helix is not configured on its side (no AI provider).";
            default -> "Helix answered with HTTP " + status + ".";
        };
    }

    private static Duration remaining(long deadline) {
        var nanos = deadline - System.nanoTime();
        return nanos <= 0 ? Duration.ofMillis(1) : Duration.ofNanos(nanos);
    }

    private static String segment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void closeQuietly(InputStream body) {
        try {
            body.close();
        } catch (IOException ignored) {
            // Closing is how a stalled read is ended; a failure to close ends nothing new.
        }
    }

    /**
     * One ask as it went, gathered while it runs and recorded once when it
     * ends: the legs in the order they were sent, the last HTTP status, the
     * thread. Nothing here holds the key; the product id is withheld as each
     * leg is written.
     */
    private static final class Heard {
        final String title;
        final long began;
        final List<Map<String, Object>> legs = new ArrayList<>();
        Integer status;
        String threadId;
        String runId;
        boolean continued;
        String outcome;
        String failure;
        boolean askedBack;

        Heard(String title, long began) {
            this.title = title;
            this.began = began;
        }

        Map<String, Object> leg(String method, String path, Map<String, Object> sent) {
            var leg = new LinkedHashMap<String, Object>();
            leg.put("method", method);
            leg.put("path", path);
            if (sent != null) {
                leg.put("sent", sent);
            }
            legs.add(leg);
            return leg;
        }
    }

    /**
     * Records the ask on the wire, and never lets doing so affect it: the
     * answer has been decided before this runs and nothing here can change
     * it. See {@link WireTap} for why the capture is always subordinate.
     */
    private void onTheWire(Heard heard, AdvisorAnswer answer) {
        if (wire == null || !wire.enabled()) {
            return;
        }
        try {
            var about = AskedFor.current();
            var request = new LinkedHashMap<String, Object>();
            var ref = about != null && about.enrichmentRef() != null ? about.enrichmentRef() : refIn(heard.title);
            if (ref != null) {
                request.put("enrichment", ref);
            }
            // Feedback is named by its HFB- item, so the Connectors page can say which one Helix last took.
            var feedback = feedbackIn(heard.title);
            if (feedback != null) {
                request.put("feedback", feedback);
            }
            if (about != null && about.kind() != null) {
                request.put("kind", about.kind());
            }
            request.put("advisor", NAME);
            request.put("channel", CHANNEL);
            if (heard.threadId != null) {
                request.put("threadId", heard.threadId);
                request.put("thread", heard.continued ? "continued" : "new");
            }
            if (heard.runId != null) {
                request.put("runId", heard.runId);
            }
            if (heard.outcome != null) {
                request.put("outcome", heard.outcome);
            }
            if (heard.failure != null) {
                request.put("failure", heard.failure);
            }
            if (heard.askedBack) {
                request.put("askedBack", true);
            }
            request.put("exchanges", heard.legs);
            var answered = answer != null && answer.answered();
            var outcome = answered ? WireTap.Outcome.ANSWERED
                    : heard.status != null && heard.status >= 400 && heard.status < 500 ? WireTap.Outcome.REFUSED
                    : WireTap.Outcome.FAILED;
            CallerIdentity onBehalfOf = about == null ? null : about.onBehalfOf();
            wire.record(WireTap.Channel.HTTP, WireTap.Direction.OUTBOUND,
                    about != null && about.kind() != null ? about.kind() : "ask",
                    onBehalfOf, com.isc.edrak.session.OriginSession.current(), null, WIRE_ENDPOINT, request,
                    answered ? answer.text() : null, outcome,
                    answered ? null : answer == null ? "The ask to Helix ended without an answer." : answer.failure(),
                    (System.nanoTime() - heard.began) / 1_000_000L, heard.status);
        } catch (RuntimeException notRecorded) {
            log.warn("The wire was not recorded for a Helix ask: {}", notRecorded.getMessage());
        }
    }

    private static final java.util.regex.Pattern ENR = java.util.regex.Pattern.compile("ENR-\\d+");

    /** The {@code ENR-} ref a title names, when nothing was bound; null when it names none. */
    static String refIn(String title) {
        if (title == null) {
            return null;
        }
        var m = ENR.matcher(title);
        return m.find() ? m.group() : null;
    }

    private static final java.util.regex.Pattern HFB = java.util.regex.Pattern.compile("HFB-\\d{8}");

    /** The {@code HFB-} feedback item a title names (feedback is sent as "EdrakQi feedback HFB-…"); null when none. */
    static String feedbackIn(String title) {
        if (title == null) {
            return null;
        }
        var m = HFB.matcher(title);
        return m.find() ? m.group() : null;
    }

    /** A plain, key-free reason the call ended without an answer. */
    static final class Refused extends RuntimeException {
        /** The thread is gone (404 on a run in it, or a run that failed thread-gone), and a new one may be started. */
        final boolean threadUnknown;

        Refused(String message) {
            this(message, false);
        }

        Refused(String message, boolean threadUnknown) {
            super(message, null, false, false);
            this.threadUnknown = threadUnknown;
        }
    }
}
