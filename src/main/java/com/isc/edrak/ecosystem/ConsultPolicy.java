package com.isc.edrak.ecosystem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * How often EdrakQi may ask an enterprise endpoint the same question.
 *
 * <p>On 27 September Labeeb's provider refused a prompt-cache key, and every
 * {@code generate_text} call failed for two hours. EdrakQi answered by asking
 * again, immediately, on every render: Labeeb's team counted 28 calls in one
 * minute and the same request sent ten times. The failure was theirs; the
 * storm was ours, and a storm is how one side's outage becomes both sides'.
 *
 * <p>Three rules, in the enterprise's own words:
 *
 * <ul>
 *   <li><b>Only a transient failure is worth asking again.</b> A refused prompt
 *       or a rejected argument fails the same way every time, so the default is
 *       not to retry: a failure earns a second attempt only by saying something
 *       that means "later".</li>
 *   <li><b>Two more attempts, never more, and wait between them</b> — about two
 *       seconds, then about eight, each with jitter so a hundred renders do not
 *       return together.</li>
 *   <li><b>After five failures in a row the endpoint is left alone for a
 *       minute.</b> Asking a system that is down is not diligence.</li>
 * </ul>
 *
 * <p>The breaker counts per endpoint: Labeeb being unreachable says nothing
 * about any other MCP.
 */
@Component
public class ConsultPolicy {

    private static final Logger log = LoggerFactory.getLogger(ConsultPolicy.class);

    /** The first attempt plus two more. */
    static final int ATTEMPTS = 3;
    /** Roughly two seconds, then eight; jitter is added to each. */
    private static final Duration[] WAIT = {Duration.ofSeconds(2), Duration.ofSeconds(8)};
    static final int FAILURES_BEFORE_PAUSE = 5;
    static final Duration PAUSE = Duration.ofSeconds(60);

    /**
     * What an endpoint says when the answer might exist later. Anything else —
     * an invalid argument, a refused prompt, a tool nobody allowed — is a fact
     * about the request, and asking again only spends both sides' capacity.
     */
    private static final String[] MEANS_LATER = {
            "could not generate the text right now",
            "try again later",
            "did not finish within",
            "timed out", "timeout", "deadline",
            "too many requests", "rate limit", "429",
            "500", "502", "503", "504",
            "temporarily unavailable", "service unavailable", "overloaded",
            "connection reset", "connection refused", "broken pipe",
            "no route to host", "unexpectedeof", "unexpected end of",
    };

    /**
     * What an endpoint says when it has answered and the answer is about the
     * request: a tool that does not exist, arguments it will not take, a body
     * it could not parse. JSON-RPC's own codes for "I understood you and the
     * fault is yours".
     */
    private static final String[] ABOUT_THE_REQUEST = {
            "-32600", "-32601", "-32602", "-32603", "-32700",
            "unknown tool", "method not found", "invalid params", "invalid request",
    };

    private final Map<UUID, AtomicInteger> consecutiveFailures = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> pausedUntilMillis = new ConcurrentHashMap<>();

    /** Whether a failure that said this may be put to the endpoint again. */
    public boolean meansLater(String why) {
        if (why == null || why.isBlank()) {
            // Silence is not a transient signal. It is the one failure that
            // looked retryable and was not: a declined answer comes back empty.
            return false;
        }
        var said = why.toLowerCase(Locale.ROOT);
        for (var phrase : MEANS_LATER) {
            if (said.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the endpoint answered, and the answer was about the request.
     *
     * <p>It reaches EdrakQi as a failed call because the protocol error is
     * thrown rather than returned, but nothing is wrong with the endpoint:
     * Labeeb answering "Unknown tool: ask_with_tools" is Labeeb working. Five
     * of those in a row would otherwise have rested the whole enterprise for a
     * minute — the conversation's model with it — over a name EdrakQi should
     * not have been sending.
     */
    public boolean aboutTheRequest(String why) {
        if (why == null || why.isBlank()) {
            return false;
        }
        var said = why.toLowerCase(Locale.ROOT);
        for (var phrase : ABOUT_THE_REQUEST) {
            if (said.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /** How long to wait before attempt {@code n} (1-based; attempt 1 waits not at all). */
    public Duration waitBefore(int attempt) {
        if (attempt <= 1 || attempt > ATTEMPTS) {
            return Duration.ZERO;
        }
        var base = WAIT[Math.min(attempt - 2, WAIT.length - 1)];
        // Jitter up to a quarter, so simultaneous renders do not come back together.
        return base.plusMillis(ThreadLocalRandom.current().nextLong(base.toMillis() / 4 + 1));
    }

    /** True while this endpoint is being left alone after five failures in a row. */
    public boolean resting(UUID endpoint) {
        var until = pausedUntilMillis.get(endpoint);
        return until != null && System.currentTimeMillis() < until.get();
    }

    /** Seconds still to wait, for a sentence a person or an agent can read. */
    public long restSeconds(UUID endpoint) {
        var until = pausedUntilMillis.get(endpoint);
        if (until == null) {
            return 0;
        }
        return Math.max(0, (until.get() - System.currentTimeMillis() + 999) / 1000);
    }

    /** One call answered. */
    public void answered(UUID endpoint) {
        consecutiveFailures.remove(endpoint);
        pausedUntilMillis.remove(endpoint);
    }

    /** One call failed, after every attempt it was allowed. */
    public void failed(UUID endpoint, String name) {
        var run = consecutiveFailures.computeIfAbsent(endpoint, k -> new AtomicInteger()).incrementAndGet();
        if (run >= FAILURES_BEFORE_PAUSE) {
            pausedUntilMillis.computeIfAbsent(endpoint, k -> new AtomicLong())
                    .set(System.currentTimeMillis() + PAUSE.toMillis());
            consecutiveFailures.remove(endpoint);
            log.warn("{} failed {} times in a row; leaving it alone for {} s rather than asking again",
                    name, run, PAUSE.toSeconds());
        }
    }

    /** Tests reach in here; nothing else does. */
    void forget() {
        consecutiveFailures.clear();
        pausedUntilMillis.clear();
    }
}
