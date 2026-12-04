package com.isc.edrak.wire;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.DispatcherSelector;
import org.apache.pekko.actor.typed.SupervisorStrategy;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Routers;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Where a captured exchange goes, and why it costs the caller nothing.
 *
 * <p>The request path does one thing: enqueue. No insert, no connection, no
 * transaction, no wait. Several writers then batch the rows onto connections
 * they opened once and keep, on the blocking dispatcher — so the capture never
 * competes with the work it is capturing for a pooled connection. That is the
 * lesson of the 15 September pool deadlock applied to a feature that, unlike
 * the read audit, is never worth making anybody wait for.
 *
 * <p><strong>Several writers rather than one.</strong> The read audit has a
 * single writer because a read must be audited <em>before</em> it is served
 * and ordering across readers is irrelevant. The wire is different in both
 * respects: nothing waits, and traffic arrives in bursts — eight agents driving
 * one instance, or one recall fanning into a conversation. A pool spreads those
 * bursts across connections instead of serialising them behind one, and because
 * each row is independent there is nothing an ordering guarantee would buy.
 * Rows carry their own {@code occurredAt}, so the record is ordered by when the
 * exchange happened and not by when a writer got to it.
 *
 * <p><strong>A bounded queue, and dropping is the correct failure.</strong>
 * If capture cannot keep up, the alternative to losing rows is applying
 * back-pressure to EdrakQi's own tool calls — which would make a reporting
 * feature an availability risk on the enterprise's critical path. So what may
 * wait is bounded, overflow is dropped, and the drop is counted in
 * {@code edrak.wire.dropped} so that a gap in the capture is visible as a
 * number rather than inferred from absence. A validator reading the wire can
 * then tell "nothing happened" from "we could not keep up" — the reader shows
 * the count beside the rows.
 *
 * <p>Until 17 October 2026 the bound was described here and not enforced: the
 * writers' mailboxes were Pekko's default, which is unbounded, so a tell never
 * failed and {@code edrak.wire.dropped} could not move. It is now kept here, in
 * rows and in characters, on counters the writers settle as each batch leaves
 * them — the characters because a row may now keep a mebibyte a side, and ten
 * thousand of those is not a bound.
 */
@Component
public class WireRecorder implements DisposableBean {

    /**
     * Writers. Four is chosen against the pool, not against the CPU: each
     * holds one connection for the life of the process, and taking many from a
     * pool sized for request work to serve a capture would be the 15 September
     * fault with a different cause.
     */
    private static final int WRITERS = 4;

    /**
     * Rows that may be waiting at once, across all writers. Past this the
     * capture drops rather than queues: ten thousand bounded rows is a visible
     * gap, and an unbounded queue under the same load is an outage.
     */
    private static final int WAITING_AT_MOST = 10_000;

    /**
     * Characters that may be waiting at once, across all writers, by default:
     * 64 Mi, which is at most 128 MiB of heap and room for thirty rows kept
     * whole at the largest cap. {@code edrak.wire.waiting-chars}
     * ({@code EDRAK_WIRE_WAITING_CHARS}) moves it.
     */
    static final long WAITING_CHARS_AT_MOST = 64L * 1024 * 1024;

    private final ActorSystem<WireWriterActor.Command> system;
    private final Counter dropped;
    private final Counter lost;
    private final Counter recorded;
    private final AtomicInteger waitingRows = new AtomicInteger();
    private final AtomicLong waitingChars = new AtomicLong();
    private final long waitingCharsAtMost;
    private final Instant since = Instant.now();

    public WireRecorder(DataSource dataSource, WireLive live, MeterRegistry registry,
                        @Value("${edrak.wire.enabled:true}") boolean enabled,
                        @Value("${edrak.wire.waiting-chars:" + WAITING_CHARS_AT_MOST + "}") long waitingChars) {
        this.waitingCharsAtMost = Math.max(1L, waitingChars);
        this.dropped = Counter.builder("edrak.wire.dropped")
                .description("Exchanges the capture could not keep up with; a visible gap rather than silent loss")
                .register(registry);
        this.lost = Counter.builder("edrak.wire.lost")
                .description("Exchanges handed to a writer that the database would not take")
                .register(registry);
        this.recorded = Counter.builder("edrak.wire.recorded")
                .description("Exchanges handed to the wire writers").register(registry);
        WireWriterActor.Settled settled = this::settled;
        this.system = enabled ? ActorSystem.create(Behaviors.setup(ctx -> {
            var pool = Routers.pool(WRITERS, Behaviors.supervise(WireWriterActor.create(dataSource, live, settled))
                            .onFailure(SupervisorStrategy.restart().withLimit(10, Duration.ofMinutes(1))))
                    // Round robin: every row is independent, so there is
                    // nothing to key on and nothing a sticky route would give.
                    .withRoundRobinRouting();
            var writers = ctx.spawn(pool, "writers",
                    DispatcherSelector.blocking().withMailboxFromConfig("pekko.actor.default-mailbox"));
            return Behaviors.receive(WireWriterActor.Command.class)
                    .onMessage(WireWriterActor.Write.class, m -> {
                        writers.tell(m);
                        return Behaviors.same();
                    })
                    .build();
        }), "edrak-wire") : null;
    }

    /**
     * Hands one exchange to the writers and returns.
     *
     * <p>Never throws. Anything that goes wrong here would go wrong on the
     * caller's thread, in the middle of answering an agent, for the sake of a
     * log of the answer.
     */
    public void offer(WireRow row) {
        if (system == null || row == null) {
            return;
        }
        var weight = row.weight();
        // Reserve first, then check: two callers racing for the last place
        // cannot both take it, and a refused reservation is given back.
        var rows = waitingRows.incrementAndGet();
        var chars = waitingChars.addAndGet(weight);
        if (rows > WAITING_AT_MOST || chars > waitingCharsAtMost) {
            waitingRows.decrementAndGet();
            waitingChars.addAndGet(-weight);
            dropped.increment();
            return;
        }
        try {
            system.tell(new WireWriterActor.Write(row));
            recorded.increment();
        } catch (RuntimeException full) {
            waitingRows.decrementAndGet();
            waitingChars.addAndGet(-weight);
            dropped.increment();
        }
    }

    /** A writer is done with these rows, written or not; {@code notWritten} of them are gone. */
    private void settled(List<WireRow> rows, int notWritten) {
        waitingRows.addAndGet(-rows.size());
        waitingChars.addAndGet(-rows.stream().mapToLong(WireRow::weight).sum());
        if (notWritten > 0) {
            lost.increment(notWritten);
        }
    }

    public boolean running() {
        return system != null;
    }

    /**
     * What this instance could not keep since it started: rows dropped because
     * the queue was full, and rows a writer handed to the database that it
     * would not take. In memory, per instance, and reset by a restart — said
     * beside the number by the reader, so it is not read as all-time.
     */
    public Gaps gaps() {
        return new Gaps((long) dropped.count(), (long) lost.count(), waitingRows.get(), since);
    }

    public record Gaps(long dropped, long lost, int waiting, Instant since) {
    }

    @Override
    public void destroy() {
        if (system != null) {
            // The writers flush what they are holding on PostStop, so a
            // shutdown does not discard the last partial batch.
            system.terminate();
        }
    }

    static int writers() {
        return WRITERS;
    }

    static int waitingAtMost() {
        return WAITING_AT_MOST;
    }
}
