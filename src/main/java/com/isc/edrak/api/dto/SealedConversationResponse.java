package com.isc.edrak.api.dto;

import com.isc.edrak.source.ConversationService;

import java.util.List;

/**
 * What sealing produced: the artifact, its statements, and how the pending
 * quote citations against it resolved — the unresolved ones are what a
 * validator reads first.
 */
public record SealedConversationResponse(
        SourceArtifactResponse conversation,
        List<SourceFragmentResponse> statements,
        int citationsResolved,
        int citationsConsidered,
        List<String> citationsUnresolved) {

    public static SealedConversationResponse from(ConversationService.Sealed sealed) {
        return new SealedConversationResponse(
                SourceArtifactResponse.from(sealed.conversation()),
                sealed.statements().stream().map(SourceFragmentResponse::from).toList(),
                sealed.citationsResolved(),
                sealed.citationsConsidered(),
                sealed.citationsUnresolved());
    }
}
