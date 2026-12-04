package com.isc.edrak.api.dto;

import com.isc.edrak.source.SourceFragment;

import java.util.UUID;

/**
 * @param testimony for a statement, how it came to be on the record:
 *                  {@code FIRST_HAND} (the person, signed in), {@code RELAYED}
 *                  (an agent says the person said it; see {@code relayedBy}),
 *                  or {@code NOT_STATED}; null for any other fragment
 * @param relayedBy the agent that relayed the statement, when one did
 */
public record SourceFragmentResponse(
        UUID id,
        UUID artifactId,
        String artifactPublicId,
        String locatorType,
        String locator,
        String excerpt,
        Integer sequence,
        String speakerFunction,
        java.time.Instant spokenAt,
        String testimony,
        String relayedBy) {

    public static SourceFragmentResponse from(SourceFragment fragment) {
        return new SourceFragmentResponse(
                fragment.getId(),
                fragment.getArtifact().getId(),
                fragment.getArtifact().getPublicId(),
                fragment.getLocatorType().name(),
                fragment.getLocator(),
                fragment.getExcerpt(),
                fragment.getSequence(),
                fragment.getSpeakerFunction(),
                fragment.getSpokenAt(),
                fragment.testimony(),
                fragment.getRelayedBy());
    }
}
