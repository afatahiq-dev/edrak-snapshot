package com.isc.edrak.pain.association;

import com.isc.edrak.enrichment.PainWeighed;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * After a weighing commits ({@link PainWeighed}; its {@code pain_relation} rows are on the record by then), the pain
 * version weighed is associated with the pains on the record ({@link PainAssociations}). On this component's own
 * thread, never in the committing thread's after-commit callback (which still holds that transaction's connection),
 * and in a transaction of its own: a failure here is logged and never undoes or fails the weighing.
 *
 * <p>Off unless {@code edrak.pain.association.enabled}. A bounded pilot ({@link PainAssociationPilot}) associates only
 * its experiences' pains, and catches up hourly on those weighed before the switch; without one, pains weighed before
 * the switch is turned on are associated when next weighed.
 */
@Component
public class PainAssociationTrigger {

    private static final Logger log = LoggerFactory.getLogger(PainAssociationTrigger.class);

    private final PainAssociations associations;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "pain-association");
        t.setDaemon(true);
        return t;
    });

    private final PainAssociationPilot pilot;

    public PainAssociationTrigger(PainAssociations associations, PainAssociationPilot pilot) {
        this.associations = associations;
        this.pilot = pilot;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWeighed(PainWeighed weighed) {
        if (weighed == null || weighed.painRef() == null || !associations.enabled()) {
            return;
        }
        worker.execute(() -> {
            try {
                if (!pilot.covers(weighed.painRef(), weighed.painVersion())) {
                    return;
                }
                var written = associations.associate(weighed.painRef(), weighed.painVersion());
                if (!written.isEmpty()) {
                    log.info("{}: {} association(s) proposed for {} v{}.", weighed.request(), written.size(),
                            weighed.painRef(), weighed.painVersion());
                }
            } catch (RuntimeException failure) {
                log.warn("{}: associating {} v{} failed; the weighing stands: {}", weighed.request(),
                        weighed.painRef(), weighed.painVersion(), failure.getMessage());
            }
        });
    }

    /** For tests: waits until every weighing handed to the worker so far is associated. */
    public void awaitIdle() {
        try {
            worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }
}
