package com.isc.edrak.buildercallback;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.review.BuildRequestStore;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * EdrakQi calls the builder (ADR-101, owner's decision of 3 November 2026): "when EdrakQi completes an experience it
 * triggers Labeeb; Labeeb exposes a callback endpoint." Notice + fetch: the callback carries the event only — ids,
 * versions, states — and the builder reads the package with {@code edrak.build_request}, where clearance and audit
 * stay.
 *
 * <p>Durable. {@link #announce} writes the event in the transaction that changed the build request
 * ({@code MANDATORY}): a hand-off that rolls back leaves nothing to send. After commit one attempt is made at once,
 * off the caller's thread; the scheduled worker sends whatever is still due, so a restart loses nothing. A POST
 * answered 2xx is DELIVERED; anything else (another status, a refused connection, a timeout, a redirect, which is
 * never followed) is tried again after an exponential backoff, and PARKED after the configured attempts, until an
 * administrator retries it. Every outcome is audited as SYSTEM {@code edrakqi}.
 *
 * <p>Signed. {@code X-Edrak-Signature: v1=<hex HMAC-SHA256(secret, timestamp + "." + body)>} with
 * {@code X-Edrak-Timestamp} (unix seconds, set on each attempt), {@code X-Edrak-Event-Id} and
 * {@code X-Edrak-Event-Type}. The secret is in a header's MAC only: never in a log line, a stored error or a response.
 *
 * <p>Off by default: with no URL nothing is written and nothing is sent, and the 1.1 session push and the builder's
 * MCP queue are what they were. Only requests addressed to the configured builder ({@code edrak.console.builder-agent})
 * are announced: the URL is that builder's.
 */
@Service
public class BuilderCallbacks {

    public static final String BUILD_REQUESTED = "BUILD_REQUESTED";
    public static final String BUILD_WITHDRAWN = "BUILD_WITHDRAWN";
    public static final String BUILD_LIVE = "BUILD_LIVE";

    public static final String ACTION_DELIVERED = "BUILDER_CALLBACK_DELIVERED";
    public static final String ACTION_FAILED = "BUILDER_CALLBACK_FAILED";
    public static final String ACTION_PARKED = "BUILDER_CALLBACK_PARKED";
    public static final String ACTION_RETRIED = "BUILDER_CALLBACK_RETRIED";
    public static final String OBJECT = "BUILD_REQUEST";

    public static final String HEADER_EVENT_ID = "X-Edrak-Event-Id";
    public static final String HEADER_EVENT_TYPE = "X-Edrak-Event-Type";
    public static final String HEADER_TIMESTAMP = "X-Edrak-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Edrak-Signature";
    /** The MCP tool the builder fetches the package with. */
    public static final String FETCH_TOOL = "edrak.build_request";

    static final int ERROR_CHARS = 500;
    static final int BODY_CHARS = 200;

    private static final Logger log = LoggerFactory.getLogger(BuilderCallbacks.class);
    private static final CallerIdentity EDRAKQI = CallerIdentity.system("edrakqi");

    private final BuilderCallbackProperties properties;
    private final BuilderCallbackStore store;
    private final BuildRequestStore buildRequests;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final String builder;
    private final HttpClient http;
    /** The wire (ADR-073): every notice EdrakQi sends the builder, an agent, is heard there. Optional. */
    private final com.isc.edrak.wire.WireTap wire;
    /** Every send runs here: the after-commit attempts and the worker's passes. */
    private final ExecutorService senders;

    public BuilderCallbacks(BuilderCallbackProperties properties, BuilderCallbackStore store,
                            BuildRequestStore buildRequests, AuditService audit, ObjectMapper json, Clock clock,
                            PlatformTransactionManager transactions, Environment environment,
                            @Value("${edrak.console.builder-agent:labeeb}") String builder,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.wire.WireTap> wire) {
        var invalid = properties.invalid(environment.acceptsProfiles(Profiles.of("local", "test")));
        if (invalid != null) {
            throw new IllegalStateException("The builder callback cannot start: " + invalid);
        }
        this.properties = properties;
        this.store = store;
        this.buildRequests = buildRequests;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        this.builder = builder;
        this.wire = wire == null ? null : wire.getIfAvailable();
        this.http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
        this.senders = Executors.newFixedThreadPool(2, r -> {
            var t = new Thread(r, "builder-callback");
            t.setDaemon(true);
            return t;
        });
        if (properties.enabled()) {
            log.info("Builder callback on: events for {} are POSTed to its endpoint, at most {} attempts", builder,
                    properties.maxAttempts());
        }
    }

    public boolean enabled() {
        return properties.enabled();
    }

    /**
     * Records the event for the builder in the caller's transaction, and attempts it once that commits. Nothing when
     * the callback is off or the request is addressed to another agent. Returns the event id, or null.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID announce(String type, BuildRequestStore.Row row) {
        if (!properties.enabled() || row == null || row.addressedTo() == null
                || !row.addressedTo().equalsIgnoreCase(builder)) {
            return null;
        }
        var eventId = UUID.randomUUID();
        var now = clock.instant();
        store.insert(eventId, type, row.publicId(), payload(eventId, type, now, row), now);
        afterCommit(eventId);
        return eventId;
    }

    /**
     * The notice: what changed and where to fetch it, nothing of the package — no statements, no names, no steps.
     */
    static Map<String, Object> payload(UUID eventId, String type, Instant now, BuildRequestStore.Row row) {
        var p = new LinkedHashMap<String, Object>();
        p.put("eventId", eventId.toString());
        p.put("type", type);
        p.put("occurredAt", now.toString());
        p.put("buildRef", row.publicId());
        p.put("experience", row.experiencePublicId() + "@" + row.experienceVersion());
        p.put("assembly", row.assemblyPublicId() == null ? null
                : row.assemblyPublicId() + (row.assemblyVersion() == null ? "" : "@" + row.assemblyVersion()));
        p.put("blueprint", row.blueprint() == null ? null : row.blueprint().asMap());
        p.put("state", row.state());
        p.put("restsOn", row.restsOn());
        p.put("issuedBy", "edrakqi".equalsIgnoreCase(row.issuedBy()) ? "EDRAKQI" : "PERSON");
        p.put("fetch", Map.of("tool", FETCH_TOOL, "buildRef", row.publicId()));
        return p;
    }

    private void afterCommit(UUID eventId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return; // the worker sends it
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    senders.submit(() -> attemptNow(eventId));
                } catch (RuntimeException e) {
                    log.debug("Builder callback {} left to the worker: {}", eventId, e.getClass().getSimpleName());
                }
            }
        });
    }

    /** One attempt at this event, if it is PENDING, due and not held by another sender. Runs on the sender pool. */
    void attemptNow(UUID eventId) {
        try {
            var token = UUID.randomUUID();
            var now = clock.instant();
            var claimed = tx.execute(s -> store.claim(eventId, token, now, now.plus(lease())));
            if (claimed != null && claimed.isPresent()) {
                send(claimed.get(), token);
            }
        } catch (RuntimeException e) {
            log.warn("Builder callback {} not attempted now ({}); the worker will", eventId, e.getClass().getSimpleName());
        }
    }

    private final AtomicBoolean pumping = new AtomicBoolean();

    /**
     * The worker's tick. It only hands off: the sends run on this service's own pool, never on Spring's shared
     * scheduler thread, which every other {@code @Scheduled} job waits on. One pass at a time.
     */
    @Scheduled(fixedDelayString = "${edrak.builder-callback.poll-every:PT15S}",
            initialDelayString = "${edrak.builder-callback.poll-every:PT15S}")
    public void drain() {
        if (!properties.enabled() || !pumping.compareAndSet(false, true)) {
            return;
        }
        try {
            senders.submit(this::pump);
        } catch (RuntimeException e) {
            pumping.set(false);
        }
    }

    /** Everything PENDING and due, claimed and sent one event at a time, so a claim never outlives its lease unsent. */
    private void pump() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                var token = UUID.randomUUID();
                var now = clock.instant();
                var next = tx.execute(s -> store.claimNext(token, now, now.plus(lease())));
                if (next == null || next.isEmpty()) {
                    return;
                }
                send(next.get(), token);
            }
        } catch (RuntimeException e) {
            log.warn("Builder callback pass stopped ({}); the next tick resumes it", e.getClass().getSimpleName());
        } finally {
            pumping.set(false);
        }
    }

    /** Longer than any one send can take, so a claimed event is not claimed again while it is in flight. */
    private Duration lease() {
        return properties.connectTimeout().plus(properties.requestTimeout()).plusSeconds(30);
    }

    /**
     * POSTs one claimed event and records the outcome under the claim; the HTTP call holds no transaction. The whole
     * exchange, body included, has {@code requestTimeout}: past it the exchange is cancelled and the attempt fails.
     * Only the first {@value #BODY_CAP} bytes of an answer are kept. Interrupted (the application stopping), the claim
     * is released and no attempt is counted.
     */
    private void send(BuilderCallbackStore.Callback c, UUID token) {
        var attempt = c.attempts() + 1;
        var began = System.nanoTime();
        String answered = null;
        Integer status = null;
        String error = null;
        CompletableFuture<HttpResponse<String>> exchange = null;
        try {
            var body = json.writeValueAsString(c.payload());
            var timestamp = String.valueOf(clock.instant().getEpochSecond());
            var request = HttpRequest.newBuilder(URI.create(properties.url()))
                    .timeout(properties.requestTimeout())
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "EdrakQi-builder-callback/1")
                    .header(HEADER_EVENT_ID, c.eventId().toString())
                    .header(HEADER_EVENT_TYPE, c.eventType())
                    .header(HEADER_TIMESTAMP, timestamp)
                    .header(HEADER_SIGNATURE, "v1=" + sign(properties.secret(), timestamp, body))
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            exchange = http.sendAsync(request, info -> new CappedBody());
            var response = exchange.get(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS);
            status = response.statusCode();
            answered = response.body();
            if (status < 200 || status > 299) {
                error = "HTTP " + status + snippet(response.body());
            }
        } catch (InterruptedException e) {
            if (exchange != null) {
                exchange.cancel(true);
            }
            release(c, token);
            Thread.currentThread().interrupt();
            return;
        } catch (TimeoutException e) {
            exchange.cancel(true);
            error = "no complete answer within " + properties.requestTimeout();
        } catch (ExecutionException e) {
            var cause = e.getCause() == null ? e : e.getCause();
            error = cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
        var finalStatus = status;
        var finalError = clean(error);
        onTheWire(c, attempt, finalStatus, answered, finalError, (System.nanoTime() - began) / 1_000_000L);
        try {
            tx.executeWithoutResult(s -> record(c, token, attempt, finalStatus, finalError));
        } catch (RuntimeException e) {
            log.warn("Builder callback {} outcome not recorded ({}); it stays claimed until its lease ends",
                    c.eventId(), e.getClass().getSimpleName());
        }
    }

    /**
     * Records the attempt on the wire (channel HTTP, OUTBOUND, endpoint {@code builder-callback}): the notice as sent
     * (ids and states only; never the signature, the timestamp header or the secret) and at most the kept answer.
     * Never lets the recording affect the delivery.
     */
    private void onTheWire(BuilderCallbackStore.Callback c, int attempt, Integer status, String answer, String error,
                           long durationMs) {
        if (wire == null || !wire.enabled()) {
            return;
        }
        try {
            var request = new java.util.LinkedHashMap<String, Object>();
            request.put("builder", builder);
            request.put("eventId", c.eventId().toString());
            request.put("attempt", attempt);
            request.put("notice", c.payload());
            var outcome = error == null ? com.isc.edrak.wire.WireTap.Outcome.ANSWERED
                    : status != null && status >= 400 && status < 500 ? com.isc.edrak.wire.WireTap.Outcome.REFUSED
                    : com.isc.edrak.wire.WireTap.Outcome.FAILED;
            wire.record(com.isc.edrak.wire.WireTap.Channel.HTTP, com.isc.edrak.wire.WireTap.Direction.OUTBOUND,
                    c.eventType(), null, null, null, WIRE_ENDPOINT, request, snippetOf(answer), outcome, error,
                    durationMs, status);
        } catch (RuntimeException notRecorded) {
            log.warn("The wire was not recorded for builder callback {}: {}", c.eventId(),
                    notRecorded.getClass().getSimpleName());
        }
    }

    /** The endpoint name the builder's notices are recorded under on the wire. */
    static final String WIRE_ENDPOINT = "builder-callback";

    private static String snippetOf(String body) {
        return body == null ? null : body.length() > BODY_CHARS ? body.substring(0, BODY_CHARS) : body;
    }

    /** An interrupted send: due again at once, under no claim, its attempts as they were. */
    private void release(BuilderCallbackStore.Callback c, UUID token) {
        try {
            store.release(c.eventId(), token, clock.instant()); // one statement: no transaction needed
            log.info("Builder callback {} interrupted in flight; released without counting an attempt", c.eventId());
        } catch (RuntimeException e) {
            log.info("Builder callback {} interrupted in flight; its claim lapses with its lease", c.eventId());
        }
    }

    /** The bytes of an answer kept: enough for {@value #BODY_CHARS} characters; the rest is read and dropped. */
    static final int BODY_CAP = 1024;

    /** Reads the answer to its end, keeping at most {@link #BODY_CAP} bytes of it. */
    static final class CappedBody implements HttpResponse.BodySubscriber<String> {
        private final CompletableFuture<String> result = new CompletableFuture<>();
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();

        @Override
        public CompletionStage<String> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            for (var b : items) {
                var room = BODY_CAP - kept.size();
                if (room > 0) {
                    var bytes = new byte[Math.min(room, b.remaining())];
                    b.get(bytes);
                    kept.write(bytes, 0, bytes.length);
                }
            }
        }

        @Override
        public void onError(Throwable t) {
            result.completeExceptionally(t);
        }

        @Override
        public void onComplete() {
            result.complete(kept.toString(StandardCharsets.UTF_8));
        }
    }

    private void record(BuilderCallbackStore.Callback c, UUID token, int attempt, Integer status, String error) {
        var now = clock.instant();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("eventId", c.eventId().toString());
        detail.put("eventType", c.eventType());
        detail.put("attempt", attempt);
        detail.put("status", status == null ? "" : status);
        if (error == null) {
            if (!store.delivered(c.eventId(), token, attempt, status, now)) {
                return; // the claim was lost (its lease ran out and another sender holds it): theirs to record
            }
            if (BUILD_REQUESTED.equals(c.eventType())) {
                buildRequests.calledBack(c.buildRef(), c.eventId());
            }
            audit.recordAllowed(EDRAKQI, ACTION_DELIVERED, OBJECT, null, c.buildRef(), null, detail);
            log.info("Builder callback {} {} for {} delivered on attempt {}", c.eventType(), c.eventId(), c.buildRef(),
                    attempt);
            return;
        }
        var parked = attempt >= properties.maxAttempts();
        var next = parked ? now : now.plus(backoff(attempt));
        if (!store.failed(c.eventId(), token, attempt, status, error, now, next, parked)) {
            return; // the claim was lost: theirs to record
        }
        detail.put("error", error);
        if (parked) {
            audit.recordFailed(EDRAKQI, ACTION_PARKED, OBJECT, null, c.buildRef(), null, detail);
            log.warn("Builder callback {} {} for {} PARKED after {} attempts: {}", c.eventType(), c.eventId(),
                    c.buildRef(), attempt, error);
        } else {
            detail.put("nextAttemptAt", next.toString());
            audit.recordFailed(EDRAKQI, ACTION_FAILED, OBJECT, null, c.buildRef(), null, detail);
            log.info("Builder callback {} for {} failed on attempt {} ({}); next at {}", c.eventId(), c.buildRef(),
                    attempt, error, next);
        }
    }

    /** initialBackoff × 2^(attempt−1), at most maxBackoff. */
    Duration backoff(int attempt) {
        var wait = properties.initialBackoff();
        for (int i = 1; i < attempt && wait.compareTo(properties.maxBackoff()) < 0; i++) {
            wait = wait.multipliedBy(2);
        }
        return wait.compareTo(properties.maxBackoff()) > 0 ? properties.maxBackoff() : wait;
    }

    /** hex HMAC-SHA256(secret, timestamp + "." + body). */
    public static String sign(String secret, String timestamp, String body) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    private static String snippet(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        var s = body.strip();
        return ": " + (s.length() > BODY_CHARS ? s.substring(0, BODY_CHARS) + "…" : s);
    }

    /** No URL, no secret, no control characters, at most {@value #ERROR_CHARS} characters. */
    private String clean(String error) {
        if (error == null) {
            return null;
        }
        var s = error;
        if (properties.url() != null) {
            s = s.replace(properties.url(), "{callback-url}");
        }
        if (properties.secret() != null) {
            s = s.replace(properties.secret(), "{secret}");
        }
        s = s.replaceAll("\\p{Cntrl}", " ");
        return s.length() > ERROR_CHARS ? s.substring(0, ERROR_CHARS - 1) + "…" : s;
    }

    // ---- what a person reads and does ------------------------------------------------------------------------------

    /** A build request's events, oldest first, or the latest across requests. People only. */
    @Transactional(readOnly = true)
    public List<BuilderCallbackStore.Callback> list(String buildRef, String state, CallerIdentity caller) {
        refuseAgents(caller);
        if (buildRef != null) {
            return store.forBuild(buildRef);
        }
        return store.recent(state == null || state.isBlank() ? null : state.strip().toUpperCase(), 100);
    }

    /** An administrator puts a PARKED event back in the queue; it is attempted at once after commit. */
    @Transactional
    public BuilderCallbackStore.Callback retry(UUID eventId, CallerIdentity caller) {
        refuseAgents(caller);
        if (!caller.hasScope(com.isc.edrak.accounts.ConsoleAccounts.SCOPE_ADMIN)) {
            throw new NotAuthorizedException("Retrying a parked builder callback is an administrator's act.");
        }
        var c = store.find(eventId).orElseThrow(() -> new RefusedException("CALLBACK_NOT_FOUND", 404,
                "No builder callback " + eventId + ".", "List them with GET /api/v1/builder-callbacks."));
        if (!properties.enabled()) {
            throw new RefusedException("CALLBACK_OFF", 409, "The builder callback is off on this instance "
                    + "(EDRAK_BUILDER_CALLBACK_URL is not set).", "Set it and restart, then retry.");
        }
        if (!store.requeue(eventId, clock.instant())) {
            throw new RefusedException("CALLBACK_NOT_PARKED", 409, "Builder callback " + eventId + " is " + c.state()
                    + "; only a PARKED one is retried.", "A PENDING one is retried by the worker on its own.");
        }
        audit.recordAllowed(caller, ACTION_RETRIED, OBJECT, null, c.buildRef(), null,
                Map.of("eventId", eventId.toString(), "eventType", c.eventType(), "attemptsBefore", c.attempts()));
        afterCommit(eventId);
        return store.find(eventId).orElseThrow();
    }

    static void refuseAgents(CallerIdentity caller) {
        if (caller == null || caller.actorType() != ActorType.HUMAN) {
            throw new NotAuthorizedException("Builder callbacks are read and retried by people at ISC, not by agents.");
        }
    }

    @PreDestroy
    void stop() {
        senders.shutdownNow();
    }
}
