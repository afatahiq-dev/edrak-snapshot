package com.isc.edrak.helixfeedback;

/**
 * Where feedback goes when it leaves. Helix offers no tool that takes knowledge in, so it goes as a message in the
 * Helix thread of the subject it is about ({@link HelixThreadIngest}), through {@code HelixAdvisorClient}, which the
 * wire already hears (ADR-073), so no new channel is opened beside it.
 */
public interface HelixIngest {

    /** Whether there is anywhere to send to. */
    boolean available();

    /** A name for the record ({@code helix_feedback.sent_via}). */
    String name();

    /**
     * Sends one item's payload, exactly as queued.
     *
     * @throws RuntimeException when it was not taken; the item stays QUEUED
     */
    void send(HelixFeedbackStore.Row item);
}
