package com.isc.edrak.session.delivery;

import org.apache.camel.ProducerTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** After the writing transaction commits, the event enters the Camel ingress. */
@Component
public class SessionEventIngress {

    private final ProducerTemplate producer;

    public SessionEventIngress(ProducerTemplate producer) {
        this.producer = producer;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCommitted(SessionEventCommitted committed) {
        producer.sendBody(SessionDeliveryRoutes.INGRESS, committed);
    }
}
