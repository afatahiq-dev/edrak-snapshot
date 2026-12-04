package com.isc.edrak.api;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.retention.RetentionService;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/** Forgetting (ADR-042): the review, and the one audited act. */
@RestController
@RequestMapping("/api/v1/admin/retention")
public class RetentionController {

    private final RetentionService retention;
    private final CallerIdentityResolver callerResolver;

    public RetentionController(RetentionService retention, CallerIdentityResolver callerResolver) {
        this.retention = retention;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public RetentionService.Review review() {
        if (!callerResolver.current().mayReadProposals()) {
            throw new NotAuthorizedException("The retention review reads proposals; it needs the propose or validate scope.");
        }
        return retention.review();
    }

    /** Purges read audit older than the policy allows; {@code dryRun=true} (the default) only counts. */
    @PostMapping("/read-audit/purge")
    public RetentionService.Purge purge(@RequestParam(required = false) Instant before,
                                        @RequestParam(defaultValue = "true") boolean dryRun) {
        return retention.purgeReadAudit(before, dryRun, callerResolver.current());
    }
}
