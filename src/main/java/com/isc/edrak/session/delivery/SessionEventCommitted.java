package com.isc.edrak.session.delivery;

import com.isc.edrak.session.SessionChannel;

/**
 * Raised inside the transaction that writes an event; handed to the Camel
 * ingress only after that transaction commits, so nothing is ever delivered
 * that is not on the record.
 */
public record SessionEventCommitted(EdrakEvent event, SessionChannel channel) {
}
