package com.isc.edrak.review;

import java.util.List;
import java.util.Map;

/**
 * What the review of an experience needs from the conversations that
 * produced it, asked for in the review's own terms.
 *
 * <p>The conversations live with whatever console holds them, and the review
 * must stand without one: an EdrakQi serving a console somebody else wrote,
 * or none, still reviews what is on the record. So the review owns this
 * question and the console answers it. Where nothing answers, the review has
 * no conversations to list and no reveals to draw from, which is what it
 * would have found in an empty store.
 */
public interface ConversationsOfExperience {

    /** A conversation that produced an object, as the review lists it. */
    record Conversation(String id, String purpose, String openedBy, String counterpart, String openedAt) {
    }

    /** A conversation whose latest reveal nobody recorded as an experience yet. */
    record UnrecordedReveal(String id, String openedBy, String purpose, String counterpart, String openedAt,
                            Map<String, Object> reveal) {
    }

    /** The conversations that produced the object with this public id, oldest first. */
    List<Conversation> producing(String publicId);

    /** The last reveal of the conversations that produced this object, newest conversation last; null when none. */
    Map<String, Object> latestRevealFor(String publicId);

    /** Conversations that revealed an experience nobody recorded: everyone's when {@code openedBy} is null, else one person's. */
    List<UnrecordedReveal> unrecordedReveals(String openedBy);
}
