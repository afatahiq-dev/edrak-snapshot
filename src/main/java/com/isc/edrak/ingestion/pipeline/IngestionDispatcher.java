package com.isc.edrak.ingestion.pipeline;

import com.isc.edrak.ingestion.IngestionJob;
import com.isc.edrak.ingestion.IngestionJobRepository;
import com.isc.edrak.ingestion.IngestionMetrics;
import com.isc.edrak.ingestion.IngestionProperties;
import com.isc.edrak.ingestion.IngestionStages;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.component.seda.SedaEndpoint;
import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.javadsl.AskPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Where the upload hands over to the routes, where the routes hand over to
 * the actors, and where the record is swept for jobs that lost their actor.
 * Owns the actor system for the service's lifetime.
 */
@Component
public class IngestionDispatcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(IngestionDispatcher.class);

    private final ActorSystem<IngestionSupervisor.Command> system;
    private final ProducerTemplate producer;
    private final CamelContext camel;
    private final IngestionJobRepository jobs;
    private final IngestionProperties properties;
    private final IngestionMetrics metrics;
    private final Clock clock;
    private final AtomicBoolean firstSweep = new AtomicBoolean(true);
    private volatile SedaEndpoint queue;

    private static final String QUEUE_URI_PREFIX = IngestionRoutes.QUEUE.replace("seda:", "seda://");

    public IngestionDispatcher(IngestionStages stages, ProducerTemplate producer, CamelContext camel,
                               IngestionJobRepository jobs, IngestionProperties properties,
                               IngestionMetrics metrics, Clock clock) {
        this.producer = producer;
        this.camel = camel;
        this.jobs = jobs;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
        this.system = ActorSystem.create(IngestionSupervisor.create(stages, properties, metrics), "edrak-ingestion");
        metrics.queueDepthFrom(this::queueDepth);
    }

    /** Jobs waiting in the hand-off for a consumer. */
    public int queueDepth() {
        var endpoint = queue;
        if (endpoint == null) {
            // The route's own endpoint, not one created here: creating a second
            // seda endpoint of the same name with a different size is refused.
            endpoint = camel.getEndpoints().stream()
                    .filter(SedaEndpoint.class::isInstance)
                    .map(SedaEndpoint.class::cast)
                    .filter(e -> e.getEndpointUri().startsWith(QUEUE_URI_PREFIX))
                    .findFirst().orElse(null);
            queue = endpoint;
        }
        return endpoint == null ? 0 : endpoint.getCurrentQueueSize();
    }

    /** Whether the queue can take one more job now. Checked before the record is written, so a refusal leaves nothing behind. */
    public boolean hasCapacity() {
        return queueDepth() < properties.queue().size();
    }

    /** The upload's record and bytes are committed: the job enters the routes. */
    public void enqueue(IngestionJob job) {
        producer.sendBody(IngestionRoutes.INGRESS,
                new IngestionQueued(job.getId(), job.getPublicId(), job.getCorrelationId()));
    }

    /**
     * Camel: {@code seda:edrak.ingestion.queue} → the job's actor. The consumer
     * waits for the outcome, which is what bounds the jobs in flight to the
     * number of consumers; the actor keeps going if the wait runs out.
     */
    public void run(IngestionQueued queued) {
        try {
            var finished = AskPattern.ask(system,
                    (ActorRef<IngestionJobActor.Finished> replyTo) -> new IngestionSupervisor.Run(queued, replyTo),
                    properties.jobTimeout(), system.scheduler()).toCompletableFuture().join();
            if (finished.alreadyRunning()) {
                return;
            }
            log.info("Ingestion {} finished {}.", queued.publicId(), finished.state());
        } catch (CompletionException notAnswered) {
            // The wait ran out, or the actor system is going down with the
            // service. Either way the record says where the job stands.
            log.warn("Ingestion {} reported no outcome within {} ({}); the consumer moves on and the record is the truth.",
                    queued.publicId(), properties.jobTimeout(), String.valueOf(notAnswered.getCause()));
        }
    }

    /**
     * Camel: {@code timer:edrak.ingestion.sweep}. Re-queues queued jobs that
     * made no progress for longer than the idle threshold — on the first sweep
     * after start, any at all, because nothing can be running yet. A job whose
     * actor is alive is refused by the supervisor, so offering it is safe.
     */
    @Transactional(readOnly = true)
    public void sweep() {
        var idleBefore = firstSweep.getAndSet(false)
                ? clock.instant()
                : clock.instant().minus(properties.sweep().idleAfter());
        var lost = jobs.findOpenAsyncJobsIdleSince(idleBefore);
        for (var job : lost) {
            if (!hasCapacity()) {
                log.warn("Sweep found {} idle ingestion job(s) but the queue is full; the rest wait for the next sweep.",
                        lost.size());
                return;
            }
            log.info("Sweep re-queues ingestion {} (state {}, stage {}, idle since {}).",
                    job.getPublicId(), job.getState(), job.getStage(), job.getUpdatedAt());
            enqueue(job);
        }
    }

    /** Camel dead-letter: the route itself failed. Counted; the sweep finds the job on the record. */
    public void undeliverable(IngestionQueued queued) {
        metrics.undeliverable();
        log.warn("Ingestion {} could not be handed to the queue; it stays on the record and the sweep re-queues it.",
                queued == null ? "?" : queued.publicId());
    }

    @Override
    public void destroy() {
        system.terminate();
    }
}
