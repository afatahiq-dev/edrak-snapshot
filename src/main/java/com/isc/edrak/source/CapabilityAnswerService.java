package com.isc.edrak.source;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * A capability's answer, kept as the evidence it is.
 *
 * <p>The owner's rule of 4 October 2026: inside the enterprise an authority may
 * be a person or <em>"a capability built up and authorized - AML and risk
 * management can be represented by a capability exposed through an MCP"</em>.
 * EdrakQi could address a question to such a capability and could not accept
 * its answer as evidence of anything: {@link SourceKind} held DOCUMENT and
 * CONVERSATION, and a machine's answer is neither. So every quote of one
 * resolved to nothing and the citation gate refused the claim - correctly, and
 * uselessly, for ever.
 *
 * <p>What is recorded is not only what came back but <strong>what was
 * asked</strong>, <strong>which capability</strong> answered it, through which
 * endpoint and tool, and when. A machine's result read without its question is
 * how a narrow finding becomes a general claim; a result with no identity is
 * indistinguishable from the carrier's own words, which is the whole thing this
 * exists to settle.
 *
 * <p>Sealed on arrival, unlike a conversation. A transcript is sealed once by a
 * validator because people go on talking; a capability answered once, and the
 * answer is complete when it arrives. The checksum is taken over the question
 * and the answer together, so a stored answer cannot later be read against a
 * different question.
 */
@Service
public class CapabilityAnswerService {

    private static final Logger log = LoggerFactory.getLogger(CapabilityAnswerService.class);
    static final String ACTION_RECORD = "CAPABILITY_ANSWER_RECORDED";
    private static final String MIME = "text/plain";

    /** Between the question and the answer when they are hashed together. */
    private static final String BOUNDARY = "\n--- answered ---\n";

    private final SourceArtifactRepository artifactRepository;
    private final SourceFragmentRepository fragmentRepository;
    private final PublicIdSequence publicIdSequence;
    private final CitationService citations;
    private final AuditService auditService;
    private final Clock clock;

    public CapabilityAnswerService(SourceArtifactRepository artifactRepository,
                                   SourceFragmentRepository fragmentRepository,
                                   PublicIdSequence publicIdSequence, CitationService citations,
                                   AuditService auditService, Clock clock) {
        this.artifactRepository = artifactRepository;
        this.fragmentRepository = fragmentRepository;
        this.publicIdSequence = publicIdSequence;
        this.citations = citations;
        this.auditService = auditService;
        this.clock = clock;
    }

    /** What was recorded, and what it settled. */
    public record Recorded(String artifactPublicId, String fragmentId, int quotesResolved) {
    }

    /**
     * Records one capability's answer and binds the carrier's pending quotes
     * that it contains.
     *
     * <p>Resolution runs here for the reason it runs at a conversation's seal:
     * the moment the words exist is the moment a quote of them can be checked.
     * A quote this answer does <em>not</em> contain is left pending rather than
     * refused - the carrier may be citing another source that has not arrived
     * yet, and condemning it here would judge a quote for not being in the one
     * place that happened to be looked at.
     *
     * <p>That argument used to distinguish this method from a conversation's
     * seal, which did condemn. It no longer does: the seal binds and leaves the
     * rest pending too, so the two agree, and this reads as the place the
     * reasoning was worked out first rather than as an exception to it.
     *
     * @param asked  the question put to the capability
     * @param answer what it returned, verbatim
     */
    @Transactional
    public Recorded record(String registryId, String endpointName, String tool, String asked,
                           String answer, Classification classification, CallerIdentity caller) {
        if (answer == null || answer.isBlank()) {
            throw new IllegalArgumentException(
                    "A capability answer with no answer in it is not evidence of anything.");
        }
        if (registryId == null || registryId.isBlank()) {
            throw new IllegalArgumentException(
                    "Record which capability answered. An answer with no identity is indistinguishable "
                            + "from your own words, which is what citing it is meant to settle.");
        }
        var now = clock.instant();
        var sha256 = sha256((asked == null ? "" : asked) + BOUNDARY + answer);
        var already = artifactRepository.findBySha256(sha256);
        if (already.isPresent()) {
            // The same capability asked the same thing and said the same thing.
            // One artifact, and the quotes still bind.
            var artifact = already.get();
            var fragment = fragmentRepository.findByArtifactIdOrderByCreatedAtAsc(artifact.getId())
                    .stream().findFirst();
            var bound = fragment.map(f -> bind(caller, List.of(f))).orElse(0);
            return new Recorded(artifact.getPublicId(),
                    fragment.map(f -> f.getId().toString()).orElse(null), bound);
        }

        var artifact = new SourceArtifact(publicIdSequence.nextSourcePublicId(), sha256,
                "capability://" + registryId.trim(), MIME, null, null,
                classification == null ? Classification.INTERNAL : classification,
                null, null, now, "capability-answer", tool, caller.subject(), now,
                null, (long) answer.getBytes(StandardCharsets.UTF_8).length, null);
        artifact.asCapabilityAnswer(registryId.trim(), endpointName, tool, now);
        var saved = artifactRepository.save(artifact);

        var fragment = fragmentRepository.save(
                SourceFragment.response(saved, asked, answer.strip(), tool, now, now));
        var bound = bind(caller, List.of(fragment));

        auditService.recordAllowed(caller, ACTION_RECORD, AuditService.OBJECT_SOURCE_ARTIFACT,
                saved.getId(), saved.getPublicId(), null,
                Map.of("capability", registryId.trim(), "tool", tool == null ? "" : tool,
                        "sha256", sha256, "quotesResolved", bound));
        log.info("Recorded {}'s answer as {}; {} pending quote(s) of it resolved.",
                registryId.trim(), saved.getPublicId(), bound);
        return new Recorded(saved.getPublicId(), fragment.getId().toString(), bound);
    }

    private int bind(CallerIdentity caller, List<SourceFragment> answer) {
        return citations.bindContained(caller.subject(), answer);
    }

    private static String sha256(String text) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
    }
}
