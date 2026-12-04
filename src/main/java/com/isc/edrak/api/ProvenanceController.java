package com.isc.edrak.api;

import com.isc.edrak.provenance.CitationJudge;
import com.isc.edrak.provenance.ProvenanceCoverage;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Provenance across the record (ADR-036 amendment 2): how much of what is
 * confirmed rests on evidence anyone can follow, and the administrator's
 * judging pass over the quotes that wait for a seal.
 */
@RestController
@RequestMapping("/api/v1/provenance")
public class ProvenanceController {

    private final ProvenanceCoverage coverage;
    private final CitationJudge judge;
    private final CallerIdentityResolver callerResolver;

    public ProvenanceController(ProvenanceCoverage coverage, CitationJudge judge,
                                CallerIdentityResolver callerResolver) {
        this.coverage = coverage;
        this.judge = judge;
        this.callerResolver = callerResolver;
    }

    /**
     * Per governed type: confirmed versions by what their provenance rests on, and citations by state (resolved,
     * waiting, judged by reason). Counts only. edrak.validate, a person.
     */
    @GetMapping("/coverage")
    public ProvenanceCoverage.Coverage coverage() {
        return coverage.coverage(callerResolver.current());
    }

    /** @param createdBy only the quotes this identity cited; omit for every waiting quote */
    public record JudgeRequest(String createdBy) {
    }

    /**
     * Runs the judging pass now: binds what a sealed transcript holds, and judges with a reason every quote whose
     * conversation is over or that has waited past edrak.provenance.judge-after. Idempotent, audited; never changes
     * an object or a confirmation. edrak.admin, a person.
     */
    @PostMapping("/judge")
    public CitationJudge.Judging judge(@RequestBody(required = false) JudgeRequest request) {
        return judge.judgeAsAdministrator(callerResolver.current(), request == null ? null : request.createdBy());
    }
}
