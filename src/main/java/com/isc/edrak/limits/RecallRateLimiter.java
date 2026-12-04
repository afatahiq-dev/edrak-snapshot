package com.isc.edrak.limits;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.javadsl.AskPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionException;

/**
 * Rate limiting on recall (threat-model gap 6), per credential subject, over
 * REST and MCP alike. Wraps the recall entry points; never touches what
 * recall returns.
 *
 * <p>Each subject's bucket is an actor, asked synchronously with a short
 * timeout. A refusal is a denied {@code RECALL_RATE_LIMITED} audit row — the
 * same record every other refusal leaves (section 17) — a counter by subject
 * type, and a 429 with {@code Retry-After}. A limiter that does not answer in
 * time lets the recall through: throttling is a mitigation, and a mitigation
 * that becomes the outage has failed at its one job.
 */
@Component
public class RecallRateLimiter implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RecallRateLimiter.class);

    public static final String ACTION_RECALL_RATE_LIMITED = "RECALL_RATE_LIMITED";
    static final String OBJECT_RECALL = "RECALL_QUERY";

    private final RecallLimitProperties properties;
    private final AuditService auditService;
    private final MeterRegistry registry;
    private final ActorSystem<RateLimitSupervisor.Command> system;

    public RecallRateLimiter(RecallLimitProperties properties, AuditService auditService, MeterRegistry registry) {
        this.properties = properties;
        this.auditService = auditService;
        this.registry = registry;
        this.system = ActorSystem.create(RateLimitSupervisor.create(properties), "edrak-limits");
        // Registered at zero per subject type, so the series exist before the first refusal.
        for (var type : com.isc.edrak.security.ActorType.values()) {
            rejected(type.name()).count();
        }
    }

    /**
     * Takes one permit for the caller, or refuses the recall.
     *
     * @param surface which recall entry point asked, for the audit row
     * @throws RecallRateLimitedException when the caller is over their rate
     */
    public void acquire(CallerIdentity caller, String surface) {
        if (!properties.enabled()) {
            return;
        }
        RateLimitActor.Decision decision;
        try {
            decision = AskPattern.ask(system,
                    (ActorRef<RateLimitActor.Decision> replyTo) -> new RateLimitSupervisor.Acquire(caller.subject(), replyTo),
                    properties.askTimeout(), system.scheduler()).toCompletableFuture().join();
        } catch (CompletionException notAnswered) {
            log.warn("Recall rate limiter did not answer for {} within {}; the recall proceeds.",
                    caller.subject(), properties.askTimeout());
            return;
        }
        if (decision.granted()) {
            return;
        }
        var refusal = new RecallRateLimitedException(caller.subject(), properties.permitsPerSecond(),
                properties.burst(), decision.retryAfterSeconds());
        auditService.recordDenied(caller, ACTION_RECALL_RATE_LIMITED, OBJECT_RECALL, null, null, null,
                Map.of("surface", surface,
                        "permitsPerSecond", properties.permitsPerSecond(),
                        "burst", properties.burst(),
                        "retryAfterSeconds", decision.retryAfterSeconds()));
        rejected(caller.actorType().name()).increment();
        throw refusal;
    }

    private Counter rejected(String subjectType) {
        return Counter.builder("edrak.limits.recall.rejected")
                .tag("subject-type", subjectType.toLowerCase(Locale.ROOT))
                .description("Recalls refused because the credential was over its rate")
                .register(registry);
    }

    @Override
    public void destroy() {
        system.terminate();
    }
}
