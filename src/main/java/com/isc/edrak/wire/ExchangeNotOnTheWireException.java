package com.isc.edrak.wire;

/**
 * No such exchange was captured.
 *
 * <p>Its own type rather than a generic not-found, because the absence is
 * informative: an id that names nothing may mean the capture was off when that
 * call happened, or that the row has been disposed of under retention — not
 * that the call never occurred. The message says so rather than implying the
 * traffic did not exist.
 */
public class ExchangeNotOnTheWireException extends RuntimeException {

    public ExchangeNotOnTheWireException(String id) {
        super("No exchange %s is on the wire. It may have happened while the capture was off, "
                .formatted(id) + "or been disposed of under retention; absence here is not proof "
                + "the call did not happen.");
    }
}
