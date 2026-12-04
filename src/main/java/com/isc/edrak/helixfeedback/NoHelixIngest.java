package com.isc.edrak.helixfeedback;

/**
 * Nowhere to send: every item stays QUEUED for the owner to read and export. No longer the bean — feedback goes as a
 * message in the subject's Helix thread ({@link HelixThreadIngest}, ADR-053 amendment 4); kept for tests.
 */
public class NoHelixIngest implements HelixIngest {

    @Override
    public boolean available() {
        return false;
    }

    @Override
    public String name() {
        return "none";
    }

    @Override
    public void send(HelixFeedbackStore.Row item) {
        throw new IllegalStateException("Helix offers no tool that takes knowledge in; " + item.publicId()
                + " stays queued.");
    }
}
