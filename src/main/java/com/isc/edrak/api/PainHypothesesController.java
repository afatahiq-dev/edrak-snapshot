package com.isc.edrak.api;

import com.isc.edrak.hypothesis.PainHypotheses;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A pain's competing hypotheses (ADR-102 part C; V164, HYP-): the set weighed now within the reader's clearance —
 * each hypothesis's standing from validated evidence, what stays uncertain, the questions that would best tell the
 * leading ones apart — and every snapshot the set went through, each caused by what changed it. People only
 * (edrak.read; an agent is refused and audited); a pain the reader may not read is not found.
 */
@RestController
@RequestMapping("/api/v1/pains")
public class PainHypothesesController {

    private final PainHypotheses hypotheses;
    private final CallerIdentityResolver callerResolver;

    public PainHypothesesController(PainHypotheses hypotheses, CallerIdentityResolver callerResolver) {
        this.hypotheses = hypotheses;
        this.callerResolver = callerResolver;
    }

    /** The current set and its history. */
    @GetMapping("/{ref}/hypotheses")
    public PainHypotheses.PainHypothesesRead hypotheses(@PathVariable String ref) {
        return hypotheses.read(ref, callerResolver.current());
    }
}
