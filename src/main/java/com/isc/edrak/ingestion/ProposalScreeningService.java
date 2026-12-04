package com.isc.edrak.ingestion;

import com.isc.edrak.common.ContentHash;
import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * Duplicate and contradiction screening (specification section 8, stage
 * "Duplicate/Contradiction Detection").
 *
 * <p>Screening produces findings, not decisions. A duplicate is the one case
 * where the proposal is closed automatically, because re-asserting a claim
 * already confirmed word for word adds nothing and would only clutter the
 * validation queue. Everything else — including a suspected contradiction — is
 * surfaced to the validator, because similarity may discover a candidate but
 * cannot override authority (section 2).
 *
 * <p>This is the M2 implementation: lexical, over confirmed versions in the
 * same domain. Section 11 step 12 revisits contradiction detection with
 * semantic candidates once Qdrant exists at M3; the finding model here is what
 * that will populate.
 */
@Service
public class ProposalScreeningService {

    /**
     * Title overlap above which two claims are treated as covering the same
     * ground. Set to catch a rewritten version of the same rule while leaving
     * unrelated claims in the same domain alone.
     */
    public static final double CONTRADICTION_THRESHOLD = 0.6;

    private final KnowledgeVersionRepository versionRepository;
    private final ProposalFindingRepository findingRepository;
    private final Clock clock;

    public ProposalScreeningService(KnowledgeVersionRepository versionRepository,
                                    ProposalFindingRepository findingRepository,
                                    Clock clock) {
        this.versionRepository = versionRepository;
        this.findingRepository = findingRepository;
        this.clock = clock;
    }

    /**
     * Screens one proposal against confirmed memory.
     *
     * @return the findings recorded, empty when nothing was noticed
     */
    @Transactional
    public List<ProposalFinding> screen(ExtractionProposal proposal) {
        var now = clock.instant();
        var findings = new ArrayList<ProposalFinding>();
        var candidates = versionRepository.findConfirmedByAnyDomain(
                proposal.getDomainCodes().toArray(String[]::new));

        for (var confirmed : candidates) {
            if (isExactDuplicate(proposal, confirmed)) {
                findings.add(findingRepository.save(new ProposalFinding(
                        proposal.getId(), FindingType.DUPLICATE,
                        confirmed.getEntry().getId(), confirmed.getVersion(),
                        BigDecimal.ONE,
                        "Identical to confirmed %s version %d."
                                .formatted(confirmed.getEntry().getPublicId(), confirmed.getVersion()),
                        now)));
                proposal.recordDuplicate(
                        "Already confirmed as %s version %d."
                                .formatted(confirmed.getEntry().getPublicId(), confirmed.getVersion()),
                        now);
                // An exact duplicate needs no further screening: there is
                // nothing left to contradict.
                return findings;
            }

            var similarity = titleSimilarity(proposal.getTitle(), confirmed.getTitle());
            if (similarity >= CONTRADICTION_THRESHOLD) {
                findings.add(findingRepository.save(new ProposalFinding(
                        proposal.getId(), FindingType.CONTRADICTION,
                        confirmed.getEntry().getId(), confirmed.getVersion(),
                        BigDecimal.valueOf(similarity).setScale(4, RoundingMode.HALF_UP),
                        "Covers the same ground as confirmed %s version %d, with different content. "
                                .formatted(confirmed.getEntry().getPublicId(), confirmed.getVersion())
                                + "Confirming this proposal supersedes that version.",
                        now)));
            }
        }
        return findings;
    }

    /**
     * Exact duplication is judged on the claim, not on formatting: the same
     * hash basis the proposal itself uses.
     */
    private boolean isExactDuplicate(ExtractionProposal proposal, KnowledgeVersion confirmed) {
        var confirmedHash = ContentHash.sha256Hex(confirmed.getTitle() + confirmed.getContent());
        return proposal.getContentHash().equals(confirmedHash);
    }

    /**
     * Shared with recall conflict detection, and with the standing rules' contradiction check (owner,
     * 18 October 2026), so none of them can drift apart.
     */
    public static double titleSimilarity(String left, String right) {
        return TextSimilarity.jaccard(left, right);
    }
}
