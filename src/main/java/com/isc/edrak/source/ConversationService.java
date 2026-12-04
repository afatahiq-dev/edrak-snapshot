package com.isc.edrak.source;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Seals a conversation as a source artifact (ADR-036).
 *
 * <p>The transcript is hashed and stored exactly as a document would be; each
 * human utterance becomes an immutable STATEMENT fragment whose locator is
 * its sequence in that transcript — the evidentiary integrity of a fragment
 * is the artifact's hash plus its deterministic locator, and nothing else.
 * The agent's own turns are not statements: a fragment holds what a person
 * said, never what the agent made of it.
 *
 * <p>Sealing then resolves the citations the session's agent made by quote:
 * each quote is matched against the statements of this transcript and bound
 * to the one that contains it. A quote that matches nothing stays unresolved
 * with the reason — the record of an agent citing words nobody said.
 *
 * <p>Sealing is a human act with the validate scope: it fixes what the
 * evidence of a session is, and an agent must not be able to fix its own
 * evidence.
 */
@Service
public class ConversationService {

    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

    static final String ACTION_SEAL = "CONVERSATION_SEALED";
    static final String MIME = "text/plain; charset=utf-8; kind=conversation-transcript";

    private final SourceArtifactRepository artifactRepository;
    private final SourceFragmentRepository fragmentRepository;
    private final SourceObjectStore objectStore;
    private final PublicIdSequence publicIdSequence;
    private final CitationService citations;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final Clock clock;

    public ConversationService(SourceArtifactRepository artifactRepository,
                               SourceFragmentRepository fragmentRepository,
                               SourceObjectStore objectStore, PublicIdSequence publicIdSequence,
                               CitationService citations, AuditService auditService,
                               OutboxRecorder outboxRecorder, Clock clock) {
        this.outboxRecorder = outboxRecorder;
        this.artifactRepository = artifactRepository;
        this.fragmentRepository = fragmentRepository;
        this.objectStore = objectStore;
        this.publicIdSequence = publicIdSequence;
        this.citations = citations;
        this.auditService = auditService;
        this.clock = clock;
    }

    /** The sealed artifact, its statements, and what the session's citations resolved to. */
    public record Sealed(SourceArtifact conversation, List<SourceFragment> statements,
                         int citationsResolved, int citationsConsidered,
                         List<String> citationsUnresolved) {
    }

    @Transactional
    public Sealed seal(SealConversationCommand command, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException(
                    "Sealing a conversation fixes what a session's evidence is, and requires a human "
                            + "identity holding the edrak.validate scope; an agent may not seal its own evidence.");
        }
        if (command.sessionId() == null || command.sessionId().isBlank()) {
            throw new IllegalArgumentException("A conversation needs a session id.");
        }
        if (command.transcript() == null || command.transcript().length == 0) {
            throw new IllegalArgumentException("A conversation is sealed from its transcript; none was given.");
        }
        artifactRepository.findBySessionId(command.sessionId()).ifPresent(existing -> {
            throw new DuplicateSourceArtifactException(command.sessionId(), existing.getPublicId());
        });

        var sha256 = sha256(command.transcript());
        artifactRepository.findBySha256(sha256).ifPresent(existing -> {
            throw new DuplicateSourceArtifactException(sha256, existing.getPublicId());
        });
        var now = clock.instant();
        var stored = objectStore.put("conversations/" + command.sessionId().replace(':', '_') + ".jsonl",
                command.transcript(), MIME);

        var artifact = new SourceArtifact(publicIdSequence.nextSourcePublicId(), sha256, stored.objectUri(),
                MIME, command.sourceDepartment(), null, command.classification(), null, null, now,
                "k1-transcript", command.protocolVersion(), caller.subject(), now,
                command.sessionId() + ".jsonl", stored.sizeBytes(), stored.versionId());
        artifact.asConversation(command.sessionId(), command.startedAt(), command.closedAt(),
                command.agentIdentity(), command.participantFunctions(), command.protocolVersion());
        var saved = artifactRepository.save(artifact);

        var statements = new ArrayList<SourceFragment>();
        for (var statement : command.statements()) {
            if (statement.text() == null || statement.text().isBlank()) {
                continue;
            }
            statements.add(fragmentRepository.save(SourceFragment.statement(saved, statement.sequence(),
                    statement.text().strip(), statement.speakerFunction(), statement.speakerPrincipalRef(),
                    statement.spokenAt(), command.protocolVersion(), now,
                    statement.firstHand(), statement.relayedBy())));
        }

        var resolution = command.agentIdentity() == null
                ? new CitationService.Resolution(0, 0, List.of())
                : citations.resolveQuotes(command.agentIdentity(), command.startedAt(),
                        command.closedAt(), statements);

        auditService.recordAllowed(caller, ACTION_SEAL, AuditService.OBJECT_SOURCE_ARTIFACT,
                saved.getId(), saved.getPublicId(), null,
                Map.of("sessionId", command.sessionId(), "sha256", sha256,
                        "statements", statements.size(),
                        "participantFunctions", command.participantFunctions() == null
                                ? List.of() : command.participantFunctions(),
                        "citationsResolved", resolution.resolved(),
                        "citationsConsidered", resolution.considered(),
                        "citationsUnresolved", resolution.unresolved().size()));
        // Standing rules (owner, 18 October 2026): a seal is what turns a quote into a person's words, so the
        // proposals citing this session are evaluated again once it commits. Not projected: a transcript is
        // evidence, never memory (ADR-036).
        outboxRecorder.record(EventType.CONVERSATION_SEALED, OutboxRecorder.AGGREGATE_SOURCE, saved.getId(),
                saved.getPublicId(), null, Map.of("sessionId", command.sessionId(),
                        "citationsResolved", resolution.resolved()));
        if (resolution.weighedNothing()) {
            // Said out loud, because the alternative is a seal that looks like it
            // worked. On the body-supplied path the identity is typed by hand and
            // the citations hold the token's subject, so this is what a typo
            // looks like — and it used to look like success.
            log.warn("Sealed {} as {} but weighed no citation: no pending quote of '{}' falls "
                            + "between {} and {}. If that identity is not the subject the quotes "
                            + "were cited under, nothing was resolved and nothing was judged.",
                    command.sessionId(), saved.getPublicId(), command.agentIdentity(),
                    command.startedAt(), command.closedAt());
        }
        return new Sealed(saved, statements, resolution.resolved(), resolution.considered(),
                resolution.unresolved());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
