package com.isc.edrak.channel;

import com.isc.edrak.governance.RefusedException;

/**
 * The refusals of a person's own channel surface (ADR-049 amendment 2), in the API's coded shape. With channels off
 * the surface answers 404, as a route that is not there: without the handle secret there is nothing to offer.
 */
final class ChannelRefusals {

    private ChannelRefusals() {
    }

    static RefusedException notEnabled() {
        return new RefusedException("CHANNELS_NOT_ENABLED", 404,
                "Linking channels is not enabled on this EdrakQi.",
                "Engineering enables it by setting EDRAK_CHANNEL_HANDLE_SECRET (at least 32 bytes).");
    }

    static RefusedException peopleOnly() {
        return new RefusedException("PEOPLE_ONLY", 403,
                "Only a person signed in to the console has channels and conversations of their own; an agent has neither.",
                "Sign in to the console as yourself.");
    }

    static RefusedException linkNotFound(String id) {
        return new RefusedException("CHANNEL_LINK_NOT_FOUND", 404, "No live link " + id + " of yours.",
                "List your links with GET /api/v1/me/channels.");
    }

    static RefusedException conversationNotFound(String id) {
        return new RefusedException("CONVERSATION_NOT_FOUND", 404,
                "No conversation " + id + " where your words are on the record.",
                "List yours with GET /api/v1/me/conversations.");
    }
}
