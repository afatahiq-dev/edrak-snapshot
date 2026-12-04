package com.isc.edrak.provenance;

import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.source.SourceArtifactNotFoundException;
import com.isc.edrak.source.SourceFragment;
import com.isc.edrak.source.SourceFragmentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Links knowledge versions to the exact evidence spans behind them
 * (Sprint 1 item 9, specification section 7).
 *
 * <p>Section 25 requires that 100% of governed recall objects expose their
 * canonical ID and version; this is the other half of that promise - the trail
 * from a claim back to the document span it came from.
 */
@Service
public class ProvenanceService {

    private final SourceFragmentRepository fragmentRepository;

    public ProvenanceService(SourceFragmentRepository fragmentRepository) {
        this.fragmentRepository = fragmentRepository;
    }

    /**
     * Attaches evidence to a version. Called only while the version is being
     * proposed: once confirmed, its evidence set is part of the frozen record.
     */
    @Transactional
    public void attachEvidence(KnowledgeVersion version, List<String> fragmentIds) {
        if (fragmentIds == null || fragmentIds.isEmpty()) {
            return;
        }
        for (var rawId : fragmentIds) {
            version.addSourceRef(requireFragment(rawId));
        }
    }

    @Transactional(readOnly = true)
    public List<ProvenanceReference> traceEvidence(KnowledgeVersion version) {
        return version.getSourceRefs().stream()
                .map(this::toReference)
                .sorted((left, right) -> left.locator().compareTo(right.locator()))
                .toList();
    }

    private ProvenanceReference toReference(SourceFragment fragment) {
        var artifact = fragment.getArtifact();
        return new ProvenanceReference(
                fragment.getId(),
                artifact.getId(),
                artifact.getPublicId(),
                artifact.getSha256(),
                artifact.getObjectUri(),
                fragment.getLocatorType().name(),
                fragment.getLocator(),
                fragment.getExcerpt(),
                fragment.getExtractionMethod(),
                fragment.getExtractionVersion());
    }

    private SourceFragment requireFragment(String rawId) {
        UUID fragmentId;
        try {
            fragmentId = UUID.fromString(rawId);
        } catch (IllegalArgumentException exception) {
            throw new SourceArtifactNotFoundException("fragment " + rawId);
        }
        return fragmentRepository.findById(fragmentId)
                .orElseThrow(() -> new SourceArtifactNotFoundException("fragment " + rawId));
    }
}
