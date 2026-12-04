package com.isc.edrak.source;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Registers source artifacts and their evidence fragments (section 7). */
@Service
public class SourceArtifactService {

    private static final String ACTION_REGISTER = "SOURCE_REGISTERED";
    private static final String ACTION_ADD_FRAGMENT = "SOURCE_FRAGMENT_ADDED";
    // Each ends in _READ so retention counts it as the read it is.
    private static final String ACTION_READ = "SOURCE_READ";
    private static final String ACTION_READ_FRAGMENTS = "SOURCE_FRAGMENTS_READ";
    private static final String ACTION_READ_EXISTING_FRAGMENT = "SOURCE_FRAGMENT_READ";

    private final SourceArtifactRepository artifactRepository;
    private final SourceFragmentRepository fragmentRepository;
    private final PublicIdSequence publicIdSequence;
    private final AuditService auditService;
    private final Clock clock;

    public SourceArtifactService(SourceArtifactRepository artifactRepository,
                                 SourceFragmentRepository fragmentRepository,
                                 PublicIdSequence publicIdSequence,
                                 AuditService auditService,
                                 Clock clock) {
        this.artifactRepository = artifactRepository;
        this.fragmentRepository = fragmentRepository;
        this.publicIdSequence = publicIdSequence;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public SourceArtifact register(RegisterSourceArtifactCommand command, CallerIdentity caller) {
        var normalisedHash = command.sha256().trim().toLowerCase();
        artifactRepository.findBySha256(normalisedHash).ifPresent(existing -> {
            throw new DuplicateSourceArtifactException(normalisedHash, existing.getPublicId());
        });

        var now = clock.instant();
        var artifact = new SourceArtifact(
                publicIdSequence.nextSourcePublicId(),
                normalisedHash,
                command.objectUri(),
                command.mimeType(),
                command.sourceDepartment(),
                command.businessOwner(),
                command.classification(),
                command.effectiveFrom(),
                command.effectiveTo(),
                now,
                command.extractionMethod(),
                command.extractionVersion(),
                caller.subject(),
                now,
                command.originalFilename(),
                command.sizeBytes(),
                command.storageVersionId());
        var saved = artifactRepository.save(artifact);
        auditService.recordAllowed(caller, ACTION_REGISTER, AuditService.OBJECT_SOURCE_ARTIFACT,
                saved.getId(), saved.getPublicId(), null,
                Map.of("sha256", normalisedHash, "classification", saved.getClassification().name()));
        return saved;
    }

    /**
     * Locates an already-registered artifact by checksum.
     *
     * <p>Section 7 makes sha256 the duplicate-detection key. Re-uploading a
     * document Edrak already holds is a legitimate act — re-extraction with a
     * better extractor, for instance — and must resolve to the same evidence
     * rather than a second copy of it.
     */
    @Transactional(readOnly = true)
    public Optional<SourceArtifact> findByChecksum(String sha256) {
        return artifactRepository.findBySha256(sha256.trim().toLowerCase());
    }

    /**
     * Records an evidence span, or returns the one already recorded for that
     * exact locator.
     *
     * <p>Idempotent by (artifact, locator type, locator): the same span of the
     * same document is the same evidence, and it needs one identity so that
     * everything citing it points at the same row.
     *
     * <p>Returning the existing row returns its excerpt, so this is a read as
     * well as a write, and is gated like one. Without that, an uncleared caller
     * could get any fragment back just by naming its locator. The check comes
     * first so a refusal says nothing about the artifact, not even its kind.
     * The ingestion pipeline is never refused here: its uploader is cleared to
     * exactly the document's own classification.
     */
    @Transactional
    public SourceFragment addFragment(String artifactPublicId, AddSourceFragmentCommand command,
                                      CallerIdentity caller) {
        var artifact = requireArtifact(artifactPublicId);
        requireCleared(artifact, caller, ACTION_ADD_FRAGMENT);
        if (artifact.getKind() == SourceKind.CONVERSATION) {
            // ADR-036, amendment 4: a conversation's statements are fixed when
            // it is sealed, anchored to the hashed transcript. A fragment added
            // afterwards would be a locator into words the transcript may not
            // hold, which is what fabricated evidence would look like.
            throw new IllegalArgumentException(
                    "Conversation " + artifact.getPublicId() + " is sealed; its statements were fixed "
                            + "from the transcript and cannot be added to.");
        }
        var existing = fragmentRepository.findByArtifactIdAndLocatorTypeAndLocator(
                artifact.getId(), command.locatorType(), command.locator());
        if (existing.isPresent()) {
            auditService.recordRead(caller, ACTION_READ_EXISTING_FRAGMENT, AuditService.OBJECT_SOURCE_ARTIFACT,
                    artifact.getId(), artifact.getPublicId(), null,
                    Map.of("fragmentId", existing.get().getId().toString()));
            return existing.get();
        }
        var fragment = new SourceFragment(
                artifact,
                command.locatorType(),
                command.locator(),
                command.excerpt(),
                command.extractionMethod(),
                command.extractionVersion(),
                clock.instant());
        var saved = fragmentRepository.save(fragment);
        auditService.recordAllowed(caller, ACTION_ADD_FRAGMENT, AuditService.OBJECT_SOURCE_ARTIFACT,
                artifact.getId(), artifact.getPublicId(), null,
                Map.of("fragmentId", saved.getId().toString(),
                        "locatorType", saved.getLocatorType().name(),
                        "locator", saved.getLocator()));
        return saved;
    }

    /**
     * An artifact as a caller may see it: refused unless their clearance covers
     * its classification, and audited if served.
     *
     * <p>A source is the most sensitive thing EdrakQi holds. A sealed
     * conversation is people's own words, and the tracer already withholds
     * them from a reader cleared only for the knowledge distilled from them.
     * This path must not hand them back under the bare read scope.
     */
    @Transactional(readOnly = true)
    public SourceArtifact readArtifact(String publicId, CallerIdentity caller) {
        var artifact = requireArtifact(publicId);
        requireCleared(artifact, caller, ACTION_READ);
        auditService.recordRead(caller, ACTION_READ, AuditService.OBJECT_SOURCE_ARTIFACT,
                artifact.getId(), artifact.getPublicId(), null,
                Map.of("classification", artifact.getClassification().name()));
        return artifact;
    }

    /** An artifact's fragments, verbatim, behind the same gate and audit as the artifact. */
    @Transactional(readOnly = true)
    public List<SourceFragment> readFragments(String publicId, CallerIdentity caller) {
        var artifact = requireArtifact(publicId);
        requireCleared(artifact, caller, ACTION_READ_FRAGMENTS);
        var fragments = fragmentsOf(artifact.getId());
        auditService.recordRead(caller, ACTION_READ_FRAGMENTS, AuditService.OBJECT_SOURCE_ARTIFACT,
                artifact.getId(), artifact.getPublicId(), null,
                Map.of("classification", artifact.getClassification().name(),
                        "fragments", fragments.size()));
        return fragments;
    }

    private void requireCleared(SourceArtifact artifact, CallerIdentity caller, String action) {
        if (!caller.mayRead(artifact.getClassification())) {
            auditService.recordDenied(caller, action, AuditService.OBJECT_SOURCE_ARTIFACT,
                    artifact.getId(), artifact.getPublicId(), null,
                    Map.of("classification", artifact.getClassification().name()));
            throw new NotAuthorizedException(
                    "Caller is not cleared to read source " + artifact.getPublicId() + ".");
        }
    }

    @Transactional(readOnly = true)
    public SourceArtifact requireArtifact(String publicId) {
        return artifactRepository.findByPublicId(publicId)
                .orElseThrow(() -> new SourceArtifactNotFoundException(publicId));
    }

    @Transactional(readOnly = true)
    public List<SourceFragment> fragmentsOf(UUID artifactId) {
        return fragmentRepository.findByArtifactIdOrderByCreatedAtAsc(artifactId);
    }
}
