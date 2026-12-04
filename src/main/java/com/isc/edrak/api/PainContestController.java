package com.isc.edrak.api;

import com.isc.edrak.pain.PainContests;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Contests across pains (ADR-090 amendments 2 and 3): the administrator's backfill of Helix's contests, and the
 * read-only list grant review reads. A pain's own contests are under {@code /api/v1/pains/{ref}/contests}
 * ({@link PainController}).
 */
@RestController
@RequestMapping("/api/v1/pain-contests")
public class PainContestController {

    private final PainContests contests;
    private final CallerIdentityResolver callerResolver;

    public PainContestController(PainContests contests, CallerIdentityResolver callerResolver) {
        this.contests = contests;
        this.callerResolver = callerResolver;
    }

    /**
     * The contests for review (ADR-095 §3: "outcomes feed grant review, never automatic revocation"), newest first, at
     * most 500: in a shown state ({@code OPEN}, {@code RESPONDED}, {@code AWAITING_PEER}, {@code UPHELD},
     * {@code OVERTURNED}, {@code WITHDRAWN}; any when absent), of pains in an area, opened in [{@code from},
     * {@code to}), those the caller may read. With who answered and how, who decided and how, per expert and per
     * decider. Read-only. edrak.read.
     */
    @GetMapping
    public PainContestReviewResponse review(@RequestParam(required = false) String state,
                                            @RequestParam(required = false) String area,
                                            @RequestParam(required = false) Instant from,
                                            @RequestParam(required = false) Instant to) {
        var review = contests.review(state, area, from, to, callerResolver.current());
        return new PainContestReviewResponse(
                review.contests().stream().map(PainController.PainContestResponse::from).toList(),
                review.experts(), review.deciders());
    }

    /**
     * Opens a contest on every confirmed, live pain whose latest Helix weighing says it is not real or not core, as
     * happens after each weighing since contests exist; idempotent. edrak.admin.
     */
    @PostMapping("/backfill")
    public PainContests.Backfill backfill() {
        return contests.backfill(callerResolver.current());
    }

    /** The contests listed, and the outcomes per expert (how they answered, how those were decided) and per decider. */
    public record PainContestReviewResponse(List<PainController.PainContestResponse> contests,
                                            List<PainContests.ExpertTally> experts,
                                            List<PainContests.DeciderTally> deciders) {
    }
}
