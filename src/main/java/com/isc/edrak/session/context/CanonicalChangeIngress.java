package com.isc.edrak.session.context;

import org.apache.camel.ProducerTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** After the outbox handler commits, the change enters the context routes. */
@Component
public class CanonicalChangeIngress {

    private final ProducerTemplate producer;

    public CanonicalChangeIngress(ProducerTemplate producer) {
        this.producer = producer;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPublished(CanonicalChanged changed) {
        producer.sendBody(DomainContextRoutes.INGRESS, changed);
    }
}
