package com.isc.edrak.api;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.negotiation.CandidateComposer;
import com.isc.edrak.negotiation.CandidateDraft;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A person asks EdrakQi to compose a candidate experience (fix 4, ADR-074).
 *
 * <table>
 *   <tr><td>POST /api/v1/candidates/compose</td><td>{@code {painRef, experienceRef?}}: the draft EdrakQi composes
 *       from the record, each facet filled or MISSING; a person holding {@code edrak.propose}</td></tr>
 * </table>
 *
 * <p>Composing proposes nothing and confirms nothing: the draft is returned,
 * and what becomes of it is a negotiation's and then a person's. An agent does
 * not compose; it counters in the negotiation EdrakQi opens with it.
 */
@RestController
@RequestMapping("/api/v1/candidates")
public class CandidateController {

    private final CandidateComposer composer;
    private final CallerIdentityResolver callerResolver;

    public CandidateController(CandidateComposer composer, CallerIdentityResolver callerResolver) {
        this.composer = composer;
        this.callerResolver = callerResolver;
    }

    /** @param experienceRef the experience the draft remedies or extends, by {@code EXP-} or code; optional */
    public record ComposeRequest(String painRef, String experienceRef) {
    }

    @PostMapping("/compose")
    public CandidateDraft compose(@RequestBody ComposeRequest request) {
        var caller = callerResolver.current();
        if (caller.isAgent()) {
            throw new RefusedException("COMPOSING_IS_EDRAKQIS", 403, "An agent does not ask EdrakQi to compose a draft.",
                    "Counter the draft in the negotiation EdrakQi opens with you.");
        }
        return composer.compose(request == null ? null : request.painRef(),
                request == null ? null : request.experienceRef(), caller);
    }
}
