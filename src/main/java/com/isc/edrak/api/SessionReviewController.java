package com.isc.edrak.api;

import com.isc.edrak.attention.SessionReview;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What one conversation filed, for the person who decides it (owner, 1 November 2026): read here, decided through each
 * record's own confirm, reject and defer, as the signed-in person. A validator's reading; the service refuses agents a
 * second time.
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionReviewController {

    private final SessionReview review;
    private final CallerIdentityResolver callerResolver;

    public SessionReviewController(SessionReview review, CallerIdentityResolver callerResolver) {
        this.review = review;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/{publicId}/proposals")
    public SessionReview.ConversationReview conversationProposals(@PathVariable String publicId) {
        return review.of(publicId, callerResolver.current());
    }
}
