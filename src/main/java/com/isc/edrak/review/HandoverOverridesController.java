package com.isc.edrak.review;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/**
 * The hand-offs that went past EdrakQi's constitutional gate, for the monthly report (ADR-095 §3: an intervention is
 * counted and reported monthly; ADR-068 amendment 1): each person's override, with their reason, and, in WATCH, each
 * hand-off REFUSE would have refused. A validator's reading, as the own-proposal watch is; the chain asks
 * {@code edrak.validate} and this refuses agents a second time.
 */
@RestController
@RequestMapping("/api/v1/handovers")
public class HandoverOverridesController {

    private final BuildRequestStore store;
    private final HandoverGuard guard;
    private final CallerIdentityResolver callerResolver;
    private final Clock clock;

    public HandoverOverridesController(BuildRequestStore store, HandoverGuard guard,
                                       CallerIdentityResolver callerResolver, Clock clock) {
        this.store = store;
        this.guard = guard;
        this.callerResolver = callerResolver;
        this.clock = clock;
    }

    /**
     * One hand-off past the gate.
     *
     * @param outcome OVERRIDDEN (a person's written reason carried it) or WOULD_REFUSE (WATCH: REFUSE would have)
     * @param code    GATE_NOT_PASSED, GATE_NOT_RUN, MANDATORY_REQUIREMENT_FAILED or ASSEMBLY_ON_ANOTHER_VERSION
     */
    public record Item(String buildRequest, String experience, long version, String state, String issuedBy,
                       String issuedAt, String mode, String outcome, String code, String verdictRef, Boolean gatePassed,
                       List<String> failedChecks, Boolean mandatory, String overrideReason) {
    }

    /**
     * @param from         the first day counted (UTC, inclusive)
     * @param to           the day the count stops before (UTC, exclusive)
     * @param mode         the gate mode now
     * @param overridden   overrides in the period
     * @param wouldRefuse  WATCH would-refuse records in the period
     * @param withheld     of those, how many concern an experience above the reader's clearance and are not listed
     */
    public record Report(LocalDate from, LocalDate to, String mode, int overridden, int wouldRefuse, int withheld,
                         List<Item> items) {
    }

    /** From the first of this month to the first of the next, unless named. */
    @GetMapping("/overrides")
    public Report overrides(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        var caller = callerResolver.current();
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("The hand-offs past the gate are a validator's reading; agents never read them.");
        }
        var today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        var start = from != null ? from : today.withDayOfMonth(1);
        var end = to != null ? to : start.withDayOfMonth(1).plusMonths(1);
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("to must be after from.");
        }
        var rows = store.pastTheGate(start.atStartOfDay(ZoneOffset.UTC).toInstant(),
                end.atStartOfDay(ZoneOffset.UTC).toInstant());
        int overridden = 0;
        int wouldRefuse = 0;
        int withheld = 0;
        var items = new java.util.ArrayList<Item>();
        for (var p : rows) {
            var g = p.row().gate();
            if (HandoverGuard.OVERRIDDEN.equals(g.outcome())) {
                overridden++;
            } else {
                wouldRefuse++;
            }
            if (!caller.mayRead(level(p.classification()))) {
                withheld++;
                continue;
            }
            var r = p.row();
            items.add(new Item(r.publicId(), r.experiencePublicId(), r.experienceVersion(), r.state(), r.issuedBy(),
                    r.issuedAt(), g.mode(), g.outcome(), g.code(), g.verdictRef(), g.passed(), g.failedChecks(),
                    g.mandatory(), g.overrideReason()));
        }
        return new Report(start, end, guard.mode().name(), overridden, wouldRefuse, withheld, List.copyOf(items));
    }

    private static Classification level(String classification) {
        try {
            return classification == null ? Classification.RESTRICTED : Classification.valueOf(classification);
        } catch (IllegalArgumentException unknown) {
            return Classification.RESTRICTED;
        }
    }
}
