package com.isc.edrak.governance.audit;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.PostStop;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;

/**
 * The one writer of read-audit rows, on a connection of its own.
 *
 * <p>Why an actor with a dedicated connection: a read runs in a read-only
 * transaction that holds a pooled connection, and the row that audits the
 * read cannot be written on it (read-only, never flushed). Taking a second
 * pooled connection from inside the first is the classic pool deadlock —
 * found under load on 2026-09-15 at concurrency ≥ pool size, every reader
 * holding one and waiting for another. This actor never waits for the pool:
 * it opened its connection once and keeps it, so every reader that asks it
 * is answered, in order, however full the pool is. The reader still waits
 * for the answer (§17: a sensitive read is audited or not served), but it
 * waits for one insert on a free connection, not for a connection.
 *
 * <p>Autocommit on that connection: each row is its own transaction, exactly
 * as {@code REQUIRES_NEW} gave. A connection that breaks is closed and
 * reopened on the next row; the row that hit the break is reported as
 * failed to its reader, which fails the read.
 */
public final class ReadAuditWriterActor extends AbstractBehavior<ReadAuditWriterActor.Command> {

    private static final Logger log = LoggerFactory.getLogger(ReadAuditWriterActor.class);

    static final String INSERT = "insert into audit_event (id, occurred_at, actor, actor_type, agent_id, action, object_type, "
            + "object_id, object_public_id, object_version, outcome, correlation_id, detail) "
            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))";

    public sealed interface Command permits Write {
    }

    public record Write(ReadAuditRow row, ActorRef<Outcome> replyTo) implements Command {
    }

    public record Outcome(boolean written, String failure) {
        static final Outcome OK = new Outcome(true, null);
    }

    private final DataSource dataSource;
    private final ObjectMapper json;
    private Connection connection;

    public static Behavior<Command> create(DataSource dataSource, ObjectMapper json) {
        return Behaviors.setup(ctx -> new ReadAuditWriterActor(ctx, dataSource, json));
    }

    private ReadAuditWriterActor(ActorContext<Command> ctx, DataSource dataSource, ObjectMapper json) {
        super(ctx);
        this.dataSource = dataSource;
        this.json = json;
        // Taken now, before any reader can hold the pool; opened lazily it
        // would be the one connection the deadlocked readers are waiting on.
        try {
            connection();
        } catch (SQLException atStart) {
            log.warn("Read-audit writer could not open its connection at start ({}); it will retry on the first row.", atStart.getMessage());
        }
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Write.class, this::onWrite)
                .onSignal(PostStop.class, s -> {
                    closeQuietly();
                    return this;
                })
                .build();
    }

    private Behavior<Command> onWrite(Write m) {
        try {
            insert(m.row());
            m.replyTo().tell(Outcome.OK);
        } catch (SQLException | RuntimeException failure) {
            log.warn("Read-audit row {} not written: {}", m.row().action(), failure.getMessage());
            closeQuietly();
            m.replyTo().tell(new Outcome(false, failure.getMessage()));
        }
        return this;
    }

    private void insert(ReadAuditRow row) throws SQLException {
        var c = connection();
        try (var ps = c.prepareStatement(INSERT)) {
            ps.setObject(1, row.id());
            ps.setTimestamp(2, Timestamp.from(row.occurredAt()));
            ps.setString(3, row.actor());
            ps.setString(4, row.actorType().name());
            ps.setString(5, row.agentId());
            ps.setString(6, row.action());
            ps.setString(7, row.objectType());
            ps.setObject(8, row.objectId(), Types.OTHER);
            ps.setString(9, row.objectPublicId());
            if (row.objectVersion() == null) {
                ps.setNull(10, Types.BIGINT);
            } else {
                ps.setLong(10, row.objectVersion());
            }
            ps.setString(11, row.outcome().name());
            ps.setString(12, row.correlationId());
            ps.setString(13, row.detail() == null ? null : json.writeValueAsString(row.detail()));
            ps.executeUpdate();
        }
    }

    private Connection connection() throws SQLException {
        if (connection == null || connection.isClosed()) {
            connection = dataSource.getConnection();
            connection.setAutoCommit(true);
            connection.setReadOnly(false);
        }
        return connection;
    }

    private void closeQuietly() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // the pool reclaims it
            }
            connection = null;
        }
    }
}
