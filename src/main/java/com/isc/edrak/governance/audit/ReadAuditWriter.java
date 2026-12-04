package com.isc.edrak.governance.audit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.DispatcherSelector;
import org.apache.pekko.actor.typed.SupervisorStrategy;
import org.apache.pekko.actor.typed.javadsl.AskPattern;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.concurrent.CompletionException;

/**
 * Hands read-audit rows to {@link ReadAuditWriterActor} and waits for the
 * answer. Synchronous on purpose: the read is audited before it is served,
 * as it always was — what changed is that the reader no longer competes for
 * a second pooled connection while holding its first.
 *
 * <p>{@code edrak.audit.read-writer.enabled=false} restores the
 * {@code REQUIRES_NEW} path (two pooled connections per read), for a
 * deployment that would rather size the pool.
 */
@Component
public class ReadAuditWriter implements DisposableBean {

    private final boolean enabled;
    private final Duration timeout;
    private final ActorSystem<ReadAuditWriterActor.Command> system;
    private final Timer writes;
    private final Counter failures;

    public ReadAuditWriter(DataSource dataSource, ObjectMapper json, MeterRegistry registry,
                           @Value("${edrak.audit.read-writer.enabled:true}") boolean enabled,
                           @Value("${edrak.audit.read-writer.timeout:5s}") Duration timeout) {
        this.enabled = enabled;
        this.timeout = timeout;
        // One writer, supervised (a crash restarts it with a fresh connection on
        // the next row), on the blocking dispatcher: JDBC never runs on the
        // actor system's default pool. The guardian only forwards.
        this.system = enabled ? ActorSystem.create(Behaviors.setup(ctx -> {
            var writer = ctx.spawn(Behaviors.supervise(ReadAuditWriterActor.create(dataSource, json))
                    .onFailure(SupervisorStrategy.restart()), "writer", DispatcherSelector.blocking());
            return Behaviors.receive(ReadAuditWriterActor.Command.class)
                    .onMessage(ReadAuditWriterActor.Write.class, m -> {
                        writer.tell(m);
                        return Behaviors.same();
                    })
                    .build();
        }), "edrak-read-audit") : null;
        this.writes = Timer.builder("edrak.audit.read.write").description("A read-audit row handed to the writer and acknowledged").publishPercentileHistogram().register(registry);
        this.failures = Counter.builder("edrak.audit.read.failed").description("Read-audit rows the writer could not write; the read was refused").register(registry);
    }

    public boolean enabled() {
        return enabled;
    }

    /** Writes the row or throws: a read that cannot be audited is not served. */
    public void write(ReadAuditRow row) {
        var started = System.nanoTime();
        ReadAuditWriterActor.Outcome outcome;
        try {
            outcome = AskPattern.ask(system,
                    (ActorRef<ReadAuditWriterActor.Outcome> replyTo) -> new ReadAuditWriterActor.Write(row, replyTo),
                    timeout, system.scheduler()).toCompletableFuture().join();
        } catch (CompletionException notAnswered) {
            failures.increment();
            throw new IllegalStateException("The read-audit writer did not answer within " + timeout + "; the read is refused.", notAnswered);
        } finally {
            writes.record(Duration.ofNanos(System.nanoTime() - started));
        }
        if (!outcome.written()) {
            failures.increment();
            throw new IllegalStateException("The read-audit row could not be written (" + outcome.failure() + "); the read is refused.");
        }
    }

    @Override
    public void destroy() {
        if (system != null) {
            system.terminate();
        }
    }
}
