package com.isc.edrak.common;

/**
 * Enterprise data classification (specification section 7).
 *
 * <p>Extracted knowledge inherits the classification of its source artifact
 * unless an authorized downgrade is recorded (section 17).
 */
public enum Classification {
    PUBLIC(0),
    INTERNAL(10),
    CONFIDENTIAL(20),
    RESTRICTED(30);

    private final int sensitivity;

    Classification(int sensitivity) {
        this.sensitivity = sensitivity;
    }

    public boolean isAtLeastAsSensitiveAs(Classification other) {
        return this.sensitivity >= other.sensitivity;
    }

    /** A downgrade is any move to a strictly less sensitive classification. */
    public boolean isDowngradeTo(Classification target) {
        return target.sensitivity < this.sensitivity;
    }
}
