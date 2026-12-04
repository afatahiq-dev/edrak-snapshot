package com.isc.edrak.api;

import com.isc.edrak.authorityshadow.ShadowComparisonRecorder;
import com.isc.edrak.authorityshadow.ShadowReportReader;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * The authority shadow (ADR-095 §5, Phase 2): who decided each item next to who authority map v2 says would have,
 * and where capabilities stand toward qualification. Read only, except the administrator's backfill of decisions
 * taken before the shadow began; nothing here changes who decides.
 */
@RestController
@RequestMapping("/api/v1/authority-shadow")
public class AuthorityShadowController {

    private final ShadowReportReader reader;
    private final ShadowComparisonRecorder recorder;
    private final CallerIdentityResolver callerResolver;

    public AuthorityShadowController(ShadowReportReader reader, ShadowComparisonRecorder recorder,
                                     CallerIdentityResolver callerResolver) {
        this.reader = reader;
        this.recorder = recorder;
        this.callerResolver = callerResolver;
    }

    /**
     * @param from first day (ISO date, UTC); absent for the day map v2 was confirmed, else 14 days before {@code to}
     * @param to   last day, inclusive; absent for today
     */
    @GetMapping("/report")
    public ShadowReportReader.Report report(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return reader.report(from, to, callerResolver.current());
    }

    /**
     * @param outcome     MATCH, MISMATCH, NOT_COVERED or NO_MAP; absent for all
     * @param area        one area (domain code)
     * @param perspective one perspective (knowledge kind or facet code)
     * @param from        first day decided (ISO date, UTC); absent for no lower bound
     * @param to          last day decided, inclusive; absent for no upper bound
     * @param limit       at most this many, newest first: 100 by default, 500 at most
     */
    @GetMapping("/comparisons")
    public List<ShadowReportReader.Comparison> comparisons(@RequestParam(required = false) String outcome,
                                                           @RequestParam(required = false) String area,
                                                           @RequestParam(required = false) String perspective,
                                                           @RequestParam(required = false)
                                                           @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                                           @RequestParam(required = false)
                                                           @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                                           @RequestParam(required = false) Integer limit) {
        return reader.comparisons(outcome, area, perspective, from, to, limit, callerResolver.current());
    }

    /** Compares the decisions already on the record since {@code since} (ISO date); idempotent. edrak.admin. */
    @PostMapping("/backfill")
    public ShadowComparisonRecorder.Backfill backfill(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate since) {
        return recorder.backfill(since, callerResolver.current());
    }
}
