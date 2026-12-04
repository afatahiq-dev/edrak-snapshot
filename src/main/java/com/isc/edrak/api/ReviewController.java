package com.isc.edrak.api;

import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.governance.GovernanceInSessionService;
import com.isc.edrak.session.governance.ReviewDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * DEFER as a disposition (ARP-001 v1.1 §7.1, WP4): a validator looked at a
 * proposal and chose to wait. The proposal stays PROPOSED; the disposition
 * is on the record with its reason and its return date.
 */
@RestController
@RequestMapping("/api/v1/reviews")
public class ReviewController {

    private final GovernanceInSessionService governance;
    private final CallerIdentityResolver callerResolver;

    public ReviewController(GovernanceInSessionService governance, CallerIdentityResolver callerResolver) {
        this.governance = governance;
        this.callerResolver = callerResolver;
    }

    public record DeferRequest(String objectType, String publicId, Long version, String reason, String nextReviewAt) {
    }

    public record DispositionResponse(String objectType, String publicId, Long version, String status, String reason,
                                      String nextReviewAt, String decidedByFunction, String decidedAt, String executedBy,
                                      boolean due) {
        static DispositionResponse from(ReviewDisposition d, Instant now) {
            return new DispositionResponse(d.getObjectType(), d.getPublicId(), d.getVersion(), d.getStatus(), d.getReason(),
                    d.getNextReviewAt() == null ? null : d.getNextReviewAt().toString(), d.getDecidedByFunction(),
                    d.getDecidedAt().toString(), d.getExecutedBy(),
                    d.getNextReviewAt() != null && !d.getNextReviewAt().isAfter(now));
        }
    }

    @PostMapping("/defer")
    @ResponseStatus(HttpStatus.CREATED)
    public DispositionResponse defer(@RequestBody DeferRequest request) {
        var next = parseWhen(request.nextReviewAt());
        var d = governance.deferDirectly(request.objectType(), request.publicId(), request.version(), request.reason(), next,
                callerResolver.current());
        return DispositionResponse.from(d, Instant.now());
    }

    @GetMapping("/deferred")
    public List<DispositionResponse> deferred() {
        var now = Instant.now();
        return governance.openDispositions().stream().map(d -> DispositionResponse.from(d, now)).toList();
    }

    /** A date ("2026-09-24") or an instant; a date means the start of that day, UTC. */
    static Instant parseWhen(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        var t = text.strip();
        if (t.length() == 10) {
            return java.time.LocalDate.parse(t).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        }
        return Instant.parse(t);
    }
}
