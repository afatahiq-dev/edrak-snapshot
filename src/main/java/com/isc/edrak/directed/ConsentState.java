package com.isc.edrak.directed;

/** Consent to record and propose (BAIP-001 §12.4, EOC-001 art. 9): asked at OPEN, withdrawable at any time. */
public enum ConsentState {
    PENDING,
    GIVEN,
    /** The expert said no when OPEN asked. Nothing is recorded as theirs. */
    REFUSED,
    WITHDRAWN
}
