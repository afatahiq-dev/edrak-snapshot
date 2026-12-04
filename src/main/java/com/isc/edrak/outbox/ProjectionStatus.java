package com.isc.edrak.outbox;

/** What a target currently holds for one canonical object. */
public enum ProjectionStatus {
    /** The object is present in the target and matches the recorded version. */
    PROJECTED,
    /** Deliberately absent: the object is no longer visible to default recall. */
    REMOVED,
    /** The last attempt failed; the outbox event stays pending for retry. */
    FAILED
}
