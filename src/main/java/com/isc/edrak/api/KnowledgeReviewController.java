package com.isc.edrak.api;

import com.isc.edrak.api.dto.KnowledgeDecisionsRequest;
import com.isc.edrak.knowledge.KnowledgeBatchDecider;
import com.isc.edrak.knowledge.KnowledgeReview;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * The faster review screen (owner, 18 Oct 2026): read the proposals grouped by
 * area and by the conversation they came from, then decide several together.
 *
 * <p>Validators only, on both routes, and never an agent (ADR-004). As with the
 * rest of the knowledge API, no rule lives here: the read is
 * {@link KnowledgeReview}'s and each decision is the lifecycle's, reached
 * through {@link KnowledgeBatchDecider}.
 */
@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeReviewController {

    private final KnowledgeReview review;
    private final KnowledgeBatchDecider decider;
    private final CallerIdentityResolver callerResolver;

    public KnowledgeReviewController(KnowledgeReview review, KnowledgeBatchDecider decider,
                                     CallerIdentityResolver callerResolver) {
        this.review = review;
        this.decider = decider;
        this.callerResolver = callerResolver;
    }

    /**
     * The proposals awaiting a person, with counts per area and per source over
     * the whole filtered set. {@code state} is PROPOSED unless named;
     * {@code area} one domain code; {@code source} a source key from this same
     * response; {@code q} matched as the knowledge list matches it.
     * {@code limit} (default 200, at most 500) and {@code before} (the
     * {@code proposedAt} of the last item shown) page the items, newest first.
     */
    @GetMapping("/review")
    public KnowledgeReview.ReviewPage reviewProposals(
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "area", required = false) String area,
            @RequestParam(value = "source", required = false) String source,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "limit", defaultValue = "200") int limit,
            @RequestParam(value = "before", required = false) Instant before) {
        return review.review(callerResolver.current(), new KnowledgeReview.Filter(state, area, source, q),
                limit, before);
    }

    /**
     * Confirms or rejects 1 to 200 versions under one reason, each in its own
     * transaction through the lifecycle. Always 200 once the request is well
     * formed and the caller may decide: what was decided and what was refused,
     * and why, item by item.
     */
    @PostMapping("/decisions")
    public KnowledgeBatchDecider.DecisionsOutcome decideKnowledge(@Valid @RequestBody KnowledgeDecisionsRequest request) {
        return decider.decide(request.decision(), request.reason(), request.acceptsUnresolvedEvidence(),
                request.toItems(), callerResolver.current());
    }
}
