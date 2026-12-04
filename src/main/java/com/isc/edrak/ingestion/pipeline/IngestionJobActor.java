package com.isc.edrak.ingestion.pipeline;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.ingestion.DocumentParseException;
import com.isc.edrak.ingestion.IllegalIngestionTransitionException;
import com.isc.edrak.ingestion.IllegalProposalTransitionException;
import com.isc.edrak.ingestion.IngestionMetrics;
import com.isc.edrak.ingestion.IngestionNotFoundException;
import com.isc.edrak.ingestion.IngestionProperties;
import com.isc.edrak.ingestion.IngestionRun;
import com.isc.edrak.ingestion.IngestionStage;
import com.isc.edrak.ingestion.IngestionStages;
import com.isc.edrak.ingestion.IngestionState;
import com.isc.edrak.ingestion.UnsupportedSourceTypeException;
import com.isc.edrak.observability.CorrelationId;
import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;
import org.apache.pekko.actor.typed.javadsl.TimerScheduler;
import org.slf4j.MDC;

import java.util.UUID;

/**
 * One actor per job: the stages of section 8 as messages, in order, each
 * attempt a transaction of its own.
 *
 * <pre>
 * Start → Stage(PARSE) → Stage(SEGMENT) → Stage(EXTRACT) → Stage(PROPOSE) → Stage(SCREEN) → Stage(ROUTE) → stop
 *                  ╰── transient failure → Retry(stage) after a backoff, up to the configured attempts
 *                  ╰── permanent failure, or the last attempt → the job is FAILED with the reason → stop
 * </pre>
 *
 * <p>The record is the truth. {@code Start} asks it where to resume, so a
 * restarted actor — after a crash, or after the process came back — carries
 * on from the first stage the job has not finished, and never repeats one it
 * has. Whoever handed the job over hears {@link Finished} exactly once.
 */
public final class IngestionJobActor extends AbstractBehavior<IngestionJobActor.Command> {

    public sealed interface Command permits Start, Stage, Retry {
    }

    public record Start() implements Command {
    }

    public record Stage(IngestionStage stage) implements Command {
    }

    public record Retry(IngestionStage stage) implements Command {
    }

    /**
     * The outcome, to whoever waits for it.
     *
     * @param state          the terminal state, or null when the job was
     *                       already being run by another actor
     * @param alreadyRunning true when this offer was refused for that reason
     */
    public record Finished(UUID jobId, IngestionState state, boolean alreadyRunning) {
    }

    private final IngestionQueued job;
    private final IngestionStages stages;
    private final IngestionProperties properties;
    private final IngestionMetrics metrics;
    private final ActorRef<Finished> replyTo;
    private final TimerScheduler<Command> timers;
    private final IngestionRun run;

    public static Behavior<Command> create(IngestionQueued job, IngestionStages stages,
                                           IngestionProperties properties, IngestionMetrics metrics,
                                           ActorRef<Finished> replyTo) {
        return Behaviors.withTimers(timers -> Behaviors.setup(ctx ->
                new IngestionJobActor(ctx, timers, job, stages, properties, metrics, replyTo)));
    }

    private IngestionJobActor(ActorContext<Command> ctx, TimerScheduler<Command> timers, IngestionQueued job,
                              IngestionStages stages, IngestionProperties properties, IngestionMetrics metrics,
                              ActorRef<Finished> replyTo) {
        super(ctx);
        this.timers = timers;
        this.job = job;
        this.stages = stages;
        this.properties = properties;
        this.metrics = metrics;
        this.replyTo = replyTo;
        this.run = new IngestionRun(job.jobId());
        // A fresh actor and a restarted one begin the same way: by asking the record.
        ctx.getSelf().tell(new Start());
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Start.class, m -> correlated(this::onStart))
                .onMessage(Stage.class, m -> correlated(() -> onStage(m.stage())))
                .onMessage(Retry.class, m -> correlated(() -> onStage(m.stage())))
                .build();
    }

    private Behavior<Command> onStart() {
        var resumeAt = stages.resumePoint(job.jobId());
        if (resumeAt.isEmpty()) {
            // Nothing left to do: the record is terminal, or every stage is marked finished.
            return finished(stages.stateOf(job.jobId()));
        }
        getContext().getSelf().tell(new Stage(resumeAt.get()));
        return this;
    }

    private Behavior<Command> onStage(IngestionStage stage) {
        int attempt;
        try {
            attempt = stages.beginAttempt(job.jobId(), stage);
        } catch (IngestionNotFoundException gone) {
            getContext().getLog().warn("Ingestion {} is no longer on the record; stopping.", job.publicId());
            return finished(null);
        }
        try {
            var state = stages.run(stage, run);
            if (state.isTerminal()) {
                return finished(state);
            }
            var next = stage.next();
            if (next.isEmpty()) {
                return finished(state);
            }
            getContext().getSelf().tell(new Stage(next.get()));
            return this;
        } catch (RuntimeException failure) {
            return failed(stage, attempt, failure);
        }
    }

    private Behavior<Command> failed(IngestionStage stage, int attempt, RuntimeException failure) {
        var reason = failure.getClass().getSimpleName() + ": " + failure.getMessage();
        var retry = properties.retry();
        if (isTransient(failure) && attempt < retry.maxAttempts()) {
            var wait = retry.backoffFor(attempt);
            stages.attemptFailed(job.jobId(), stage, reason);
            metrics.retried();
            getContext().getLog().warn("Ingestion {} stage {} attempt {} of {} failed ({}); retrying in {}.",
                    job.publicId(), stage, attempt, retry.maxAttempts(), reason, wait);
            timers.startSingleTimer(new Retry(stage), wait);
            return this;
        }
        var job = stages.fail(this.job.jobId(), stage, reason);
        return finished(job.getState());
    }

    private Behavior<Command> finished(IngestionState state) {
        replyTo.tell(new Finished(job.jobId(), state, false));
        return Behaviors.stopped();
    }

    /**
     * What is worth trying again. A document that does not parse, a type
     * nothing accepts, a transition the state machine refuses, a caller who is
     * not allowed: none of these change by waiting. Everything else — a store
     * that did not answer, a pool that was exhausted, a lock that was lost, an
     * extractor whose provider timed out — is the kind of failure a backoff
     * is for.
     */
    static boolean isTransient(Throwable failure) {
        return !(failure instanceof DocumentParseException
                || failure instanceof UnsupportedSourceTypeException
                || failure instanceof IllegalIngestionTransitionException
                || failure instanceof IllegalProposalTransitionException
                || failure instanceof NotAuthorizedException
                || failure instanceof IllegalArgumentException);
    }

    /** The stages log under the upload's correlation id (section 19), on whichever thread runs them. */
    private Behavior<Command> correlated(java.util.function.Supplier<Behavior<Command>> handler) {
        if (job.correlationId() != null) {
            MDC.put(CorrelationId.MDC_KEY, job.correlationId());
        }
        try {
            return handler.get();
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }
}
