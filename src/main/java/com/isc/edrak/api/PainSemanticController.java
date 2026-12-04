package com.isc.edrak.api;

import com.isc.edrak.pain.semantic.PainSemanticReport;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * ADR-046 amendment 4, in shadow, for a person: what the pain index would have done at each intake, and the pairs of
 * live pains it holds as the same. Reads only (edrak.read); agents are refused.
 */
@RestController
@RequestMapping("/api/v1/pains")
public class PainSemanticController {

    private final PainSemanticReport report;
    private final CallerIdentityResolver callerResolver;

    public PainSemanticController(PainSemanticReport report, CallerIdentityResolver callerResolver) {
        this.report = report;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/semantic-shadow")
    public PainSemanticReport.PainShadowSummary painShadow(@RequestParam(defaultValue = "50") int recent) {
        return report.summary(recent, callerResolver.current());
    }

    @GetMapping("/semantic-twins")
    public PainSemanticReport.PainTwinPage painTwins(@RequestParam(required = false) String area,
                                                     @RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "25") int size) {
        return report.twins(area, page, size, callerResolver.current());
    }
}
