package com.isc.edrak.wire;

import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.PostStop;
import org.apache.pekko.actor.typed.PreRestart;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;
import org.apache.pekko.actor.typed.javadsl.TimerScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * One of several writers of wire rows, each on a connection of its own.
 *
 * <p>The capture must not cost EdrakQi anything a caller can feel, and the
 * request path here pays exactly one message enqueue. Everything after that —
 * the insert, the batching, the connection — happens on the blocking
 * dispatcher, on connections these actors opened once and keep, so a capture
 * never competes for the pool with the work it is capturing. That is the same
 * reasoning the read-audit writer was built on after the 15 September pool
 * deadlock, with one difference that matters: a read is <em>audited or not
 * served</em>, so its writer answers synchronously. A capture is never worth
 * delaying an answer for, so nothing waits for this one.
 *
 * <p>Rows are written in batches, flushed when the batch fills or after a short
 * interval, whichever comes first. A single insert per call would be correct
 * and would also mean one round trip per tool call on a system that already
 * sees thousands; batching makes the capture's cost sublinear in traffic.
 *
 * <p>What may wait for these writers is bounded by {@link WireRecorder}, in rows
 * and in characters, and each batch is settled back to it as it leaves. When
 * the bound is reached rows are dropped rather than queued, and that is the
 * right failure: the alternative to losing a row of capture is slowing down
 * the enterprise.
 */
public final class WireWriterActor extends AbstractBehavior<WireWriterActor.Command> {

    private static final Logger log = LoggerFactory.getLogger(WireWriterActor.class);

    /** Rows per insert. Large enough to matter under load, small enough that a flush is quick. */
    static final int BATCH = 50;

    /** How long a row may wait for company before it is written alone. */
    static final Duration LINGER = Duration.ofMillis(250);

    private static final String FLUSH_TIMER = "flush";

    static final String INSERT = """
            insert into mcp_exchange (id, occurred_at, direction, tool_name, caller_subject, actor_type,
                agent_id, session_public_id, mcp_session_id, correlation_id, endpoint_name, outcome,
                error_text, duration_ms, request_body, response_body, request_bytes, response_bytes, truncated,
                channel, status_code)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?, ?, ?)
            """;

    public sealed interface Command permits Write, Flush {
    }

    /** One exchange to keep. No reply: nothing waits for the capture. */
    public record Write(WireRow row) implements Command {
    }

    record Flush() implements Command {
    }

    /**
     * Told when a batch leaves this writer, written or not, so the recorder's
     * bound counts what is really waiting. {@code notWritten} rows are gone.
     */
    @FunctionalInterface
    public interface Settled {
        void settled(List<WireRow> rows, int notWritten);
    }

    private final DataSource dataSource;
    private final WireLive live;
    private final Settled settled;
    private final TimerScheduler<Command> timers;
    private final List<WireRow> waiting = new ArrayList<>(BATCH);
    private Connection connection;

    public static Behavior<Command> create(DataSource dataSource, WireLive live, Settled settled) {
        return Behaviors.setup(ctx -> Behaviors.withTimers(timers ->
                new WireWriterActor(ctx, timers, dataSource, live, settled)));
    }

    private WireWriterActor(ActorContext<Command> ctx, TimerScheduler<Command> timers,
                            DataSource dataSource, WireLive live, Settled settled) {
        super(ctx);
        this.timers = timers;
        this.dataSource = dataSource;
        this.live = live;
        this.settled = settled;
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Write.class, this::onWrite)
                .onMessage(Flush.class, m -> flush())
                .onSignal(PostStop.class, stopped -> {
                    flush();
                    close();
                    return this;
                })
                .onSignal(PreRestart.class, restarting -> {
                    // A restart discards this instance's state; what it held is
                    // lost, and said so, rather than left counted as waiting.
                    if (!waiting.isEmpty()) {
                        settled.settled(List.copyOf(waiting), waiting.size());
                        waiting.clear();
                    }
                    close();
                    return this;
                })
                .build();
    }

    private Behavior<Command> onWrite(Write message) {
        waiting.add(message.row());
        if (waiting.size() >= BATCH) {
            return flush();
        }
        if (!timers.isTimerActive(FLUSH_TIMER)) {
            timers.startSingleTimer(FLUSH_TIMER, new Flush(), LINGER);
        }
        return this;
    }

    private Behavior<Command> flush() {
        timers.cancel(FLUSH_TIMER);
        if (waiting.isEmpty()) {
            return this;
        }
        var batch = List.copyOf(waiting);
        waiting.clear();
        var written = List.<WireRow>of();
        try {
            written = insert(batch);
        } finally {
            settled.settled(batch, batch.size() - written.size());
        }
        if (!written.isEmpty()) {
            // Only after it is on the record. A console showing an exchange
            // that failed to persist would be telling a validator about
            // evidence that does not exist.
            live.arrived(written);
        }
        return this;
    }

    /**
     * The rows that reached the record: all of them, or — when the batch is
     * refused — each one that the database takes on its own.
     *
     * <p>One row the database will not take (a name past its column, say) used
     * to cost every other row in its batch. A batch refused on a connection
     * that is still good is therefore retried a row at a time, so only the row
     * at fault is lost. A batch refused because the connection is broken is
     * not: retrying fifty times against a database that is gone is the
     * unbounded retry this writer deliberately does not do.
     */
    private List<WireRow> insert(List<WireRow> batch) {
        try {
            var c = open();
            try (var insert = c.prepareStatement(INSERT)) {
                for (var row : batch) {
                    bind(insert, row);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return batch;
        } catch (SQLException | RuntimeException batchRefused) {
            if (batch.size() == 1 || !usable()) {
                // The capture is subordinate: a log line, and the rows are gone.
                // Keeping them to retry would grow without bound under exactly the
                // conditions that caused the failure.
                log.warn("The wire lost {} row(s): {}", batch.size(), batchRefused.getMessage());
                close();
                return List.of();
            }
            var written = new ArrayList<WireRow>(batch.size());
            for (var row : batch) {
                try (var insert = connection.prepareStatement(INSERT)) {
                    bind(insert, row);
                    insert.executeUpdate();
                    written.add(row);
                } catch (SQLException rowRefused) {
                    if ("23505".equals(rowRefused.getSQLState())) {
                        // Its id is already there: the refused batch got this
                        // far before it failed. It is on the record, not lost.
                        written.add(row);
                    } else {
                        log.warn("The wire lost one row ({} {}): {}", row.channel(), clipped(row.toolName()),
                                rowRefused.getMessage());
                    }
                } catch (RuntimeException rowRefused) {
                    log.warn("The wire lost one row ({} {}): {}", row.channel(), clipped(row.toolName()),
                            rowRefused.getMessage());
                }
            }
            return written;
        }
    }

    private static String clipped(String name) {
        return name.length() > 80 ? name.substring(0, 80) + "…" : name;
    }

    private boolean usable() {
        try {
            return connection != null && connection.isValid(1);
        } catch (SQLException broken) {
            return false;
        }
    }

    private void bind(java.sql.PreparedStatement insert, WireRow row) throws SQLException {
        insert.setObject(1, row.id());
        insert.setTimestamp(2, Timestamp.from(row.occurredAt()));
        insert.setString(3, row.direction());
        insert.setString(4, row.toolName());
        setOrNull(insert, 5, row.callerSubject());
        setOrNull(insert, 6, row.actorType());
        setOrNull(insert, 7, row.agentId());
        setOrNull(insert, 8, row.sessionPublicId());
        setOrNull(insert, 9, row.mcpSessionId());
        setOrNull(insert, 10, row.correlationId());
        setOrNull(insert, 11, row.endpointName());
        insert.setString(12, row.outcome());
        setOrNull(insert, 13, row.errorText());
        insert.setLong(14, row.durationMs());
        setOrNull(insert, 15, row.requestBody());
        setOrNull(insert, 16, row.responseBody());
        insert.setLong(17, row.requestBytes());
        insert.setLong(18, row.responseBytes());
        insert.setBoolean(19, row.truncated());
        insert.setString(20, row.channel());
        if (row.statusCode() == null) {
            insert.setNull(21, Types.INTEGER);
        } else {
            insert.setInt(21, row.statusCode());
        }
    }

    private static void setOrNull(java.sql.PreparedStatement insert, int at, String value) throws SQLException {
        if (value == null) {
            insert.setNull(at, Types.VARCHAR);
        } else {
            insert.setString(at, value);
        }
    }

    /** Opened once and kept; reopened after a break, on the next batch. */
    private Connection open() throws SQLException {
        if (connection == null || connection.isClosed()) {
            connection = dataSource.getConnection();
            connection.setAutoCommit(true);
        }
        return connection;
    }

    private void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // Closing a broken connection is best effort by definition.
            }
            connection = null;
        }
    }
}
