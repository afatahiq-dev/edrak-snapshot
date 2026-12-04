package com.isc.edrak.api;

import com.isc.edrak.api.dto.AddFragmentRequest;
import com.isc.edrak.api.dto.RegisterSourceRequest;
import com.isc.edrak.api.dto.SealConversationRequest;
import com.isc.edrak.api.dto.SealedConversationResponse;
import com.isc.edrak.api.dto.SourceArtifactResponse;
import com.isc.edrak.api.dto.SourceFragmentResponse;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.source.AddSourceFragmentCommand;
import com.isc.edrak.source.ConversationService;
import com.isc.edrak.source.SealConversationCommand;
import com.isc.edrak.source.RegisterSourceArtifactCommand;
import com.isc.edrak.source.SourceArtifactService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Admin API for source metadata (Sprint 1 item 10, demo steps 1 and 2). */
@RestController
@RequestMapping("/api/v1/sources")
public class SourceController {

    private final SourceArtifactService sourceService;
    private final ConversationService conversationService;
    private final CallerIdentityResolver callerResolver;

    public SourceController(SourceArtifactService sourceService,
                            ConversationService conversationService,
                            CallerIdentityResolver callerResolver) {
        this.sourceService = sourceService;
        this.conversationService = conversationService;
        this.callerResolver = callerResolver;
    }

    /**
     * Seal a conversation as a source (ADR-036): the transcript is hashed and
     * stored, each human statement becomes an immutable fragment, and the
     * quotes proposals cited during the session are bound to the statements
     * that contain them. A human validator's act, never an agent's.
     */
    @PostMapping("/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    public SealedConversationResponse seal(@Valid @RequestBody SealConversationRequest request) {
        var command = new SealConversationCommand(
                request.sessionId(),
                java.util.Base64.getDecoder().decode(request.transcript()),
                request.statements().stream()
                        .map(statement -> new SealConversationCommand.Statement(
                                statement.sequence(), statement.text(), statement.speakerFunction(),
                                statement.speakerPrincipalRef(), statement.spokenAt()))
                        .toList(),
                request.startedAt(), request.closedAt(), request.agentIdentity(),
                request.participantFunctions(), request.protocolVersion(),
                request.classification(), request.sourceDepartment());
        return SealedConversationResponse.from(
                conversationService.seal(command, callerResolver.current()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SourceArtifactResponse register(@Valid @RequestBody RegisterSourceRequest request) {
        var command = RegisterSourceArtifactCommand.metadataOnly(
                request.sha256(), request.objectUri(), request.mimeType(),
                request.sourceDepartment(), request.businessOwner(), request.classification(),
                request.effectiveFrom(), request.effectiveTo(),
                request.extractionMethod(), request.extractionVersion());
        var artifact = sourceService.register(command, callerResolver.current());
        return SourceArtifactResponse.from(artifact);
    }

    @GetMapping("/{publicId}")
    public SourceArtifactResponse get(@PathVariable String publicId) {
        return SourceArtifactResponse.from(sourceService.readArtifact(publicId, callerResolver.current()));
    }

    @PostMapping("/{publicId}/fragments")
    @ResponseStatus(HttpStatus.CREATED)
    public SourceFragmentResponse addFragment(@PathVariable String publicId,
                                                              @Valid @RequestBody AddFragmentRequest request) {
        var command = new AddSourceFragmentCommand(
                request.locatorType(), request.locator(), request.excerpt(),
                request.extractionMethod(), request.extractionVersion());
        var fragment = sourceService.addFragment(publicId, command, callerResolver.current());
        return SourceFragmentResponse.from(fragment);
    }

    @GetMapping("/{publicId}/fragments")
    public List<SourceFragmentResponse> fragments(@PathVariable String publicId) {
        return sourceService.readFragments(publicId, callerResolver.current()).stream()
                .map(SourceFragmentResponse::from)
                .toList();
    }
}
