package com.isc.edrak.enrichment.actor;

import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.Behaviors;

import java.util.UUID;

/**
 * One actor per running request, on the Helix dispatcher: it runs the request
 * to its end and stops. The record is the truth — the run itself moves the row
 * and records any failure of the advisor's — so this actor only makes sure a
 * crash of the run frees the slot instead of taking the supervisor with it.
 * A row left RUNNING by a crash of the record itself is found by the next
 * start ("interrupted by a restart").
 */
final class EnrichmentJobActor {

    private EnrichmentJobActor() {
    }

    record Run() {
    }

    static Behavior<Run> create(UUID requestId, EnrichmentWork work) {
        return Behaviors.setup(ctx -> {
            ctx.getSelf().tell(new Run());
            return Behaviors.receive(Run.class)
                    .onMessage(Run.class, m -> {
                        try {
                            work.run(requestId);
                        } catch (RuntimeException failure) {
                            ctx.getLog().warn("Enrichment request {} could not be run to its end: {}", requestId,
                                    failure.getClass().getSimpleName() + ": " + failure.getMessage());
                        }
                        return Behaviors.stopped();
                    })
                    .build();
        });
    }
}
