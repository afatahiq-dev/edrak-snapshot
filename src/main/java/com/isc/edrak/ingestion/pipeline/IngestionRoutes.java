package com.isc.edrak.ingestion.pipeline;

import org.apache.camel.builder.RouteBuilder;
import org.springframework.stereotype.Component;

/**
 * The acquisition pipeline's routes (ADR-034; threat-model gap 5), as
 * explicit Camel routes.
 *
 * <pre>
 *  direct:edrak.ingestion.received     the ingress, called after the upload's record and bytes are committed
 *      → seda:edrak.ingestion.queue    a bounded in-memory hand-off; full means the upload is refused (503),
 *                                      never that the request thread waits
 *          → IngestionDispatcher.run   one consumer per job in flight: the job's actor runs the stages,
 *                                      the consumer waits for it and takes the next
 *  timer:edrak.ingestion.sweep         the re-queue of queued jobs the process lost — on start and on a period —
 *      → IngestionDispatcher.sweep     the record is the truth; the queue is only the hand-off
 *  direct:edrak.ingestion.undeliverable the dead-letter channel: counted and logged, never lost —
 *                                      the sweep finds the job on the record and re-queues it
 * </pre>
 */
@Component
public class IngestionRoutes extends RouteBuilder {

    public static final String INGRESS = "direct:edrak.ingestion.received";
    public static final String QUEUE = "seda:edrak.ingestion.queue";
    public static final String SWEEP = "timer:edrak.ingestion.sweep";
    public static final String UNDELIVERABLE = "direct:edrak.ingestion.undeliverable";

    @Override
    public void configure() {
        errorHandler(deadLetterChannel(UNDELIVERABLE).maximumRedeliveries(0).logExhausted(false));

        from(INGRESS).routeId("edrak.ingestion.received")
                .to(QUEUE + "?size={{edrak.ingestion.queue.size:100}}&blockWhenFull=false");

        from(QUEUE + "?size={{edrak.ingestion.queue.size:100}}"
                + "&concurrentConsumers={{edrak.ingestion.queue.consumers:2}}")
                .routeId("edrak.ingestion.queue")
                .bean(IngestionDispatcher.class, "run");

        from(SWEEP + "?delay={{edrak.ingestion.sweep.period:60s}}"
                + "&period={{edrak.ingestion.sweep.period:60s}}")
                .routeId("edrak.ingestion.sweep")
                .autoStartup("{{edrak.ingestion.sweep.enabled:true}}")
                .bean(IngestionDispatcher.class, "sweep");

        from(UNDELIVERABLE).routeId("edrak.ingestion.undeliverable")
                .bean(IngestionDispatcher.class, "undeliverable");
    }
}
