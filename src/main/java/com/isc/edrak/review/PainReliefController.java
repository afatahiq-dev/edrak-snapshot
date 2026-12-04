package com.isc.edrak.review;

import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * What relieved a pain (ADR-089): the confirmed outcomes of the live builds made to remove it, read on the pain, to
 * whoever may read the pain: each outcome only when the caller may also read its build, and the people's words (and
 * the sessions they were said in) only to who may decide it, the build's builder, or the agent that proposed it.
 */
@RestController
@RequestMapping("/api/v1/pains")
public class PainReliefController {

    private final PainRegister pains;
    private final BuildOutcomeService outcomes;
    private final CallerIdentityResolver callerResolver;

    public PainReliefController(PainRegister pains, BuildOutcomeService outcomes, CallerIdentityResolver callerResolver) {
        this.pains = pains;
        this.outcomes = outcomes;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/{ref}/relief")
    public List<BuildOutcomeService.Row> relief(@PathVariable String ref) {
        var caller = callerResolver.current();
        var pain = pains.require(ref, caller);
        return outcomes.forPain(pain.getPain().getPublicId(), caller);
    }
}
