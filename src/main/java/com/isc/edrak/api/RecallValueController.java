package com.isc.edrak.api;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.recallvalue.RecallValue;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What recall did, over a period (ADR-099; docs/evaluation/recall-value.md): recall use, recalls followed by
 * something, interventions and Helix's suggestions, proposals and their decisions, contradictions surfaced.
 *
 * <p>A validator's reading, by a person: it is the evidence Architecture weighs before Phase 2, not something an
 * agent steers by. Refused to agents at the chain and again here, and the reading itself is recorded.
 */
@RestController
@RequestMapping("/api/v1/recall/value")
public class RecallValueController {

    /** Ends in {@code _READ}, so retention and the activity log treat it as a read. */
    public static final String ACTION_READ = "RECALL_VALUE_READ";
    static final String OBJECT = "RECALL_VALUE";

    /** A year: four weeks is the evidence asked for; longer is allowed, unbounded is not. */
    static final long MAX_DAYS = 366;
    static final long DEFAULT_DAYS = 28;

    private final RecallValue recallValue;
    private final AuditService audit;
    private final CallerIdentityResolver callerResolver;
    private final Clock clock;

    public RecallValueController(RecallValue recallValue, AuditService audit, CallerIdentityResolver callerResolver,
                                 Clock clock) {
        this.recallValue = recallValue;
        this.audit = audit;
        this.callerResolver = callerResolver;
        this.clock = clock;
    }

    /**
     * @param from   the first day, inclusive, YYYY-MM-DD (UTC); absent, 28 days before {@code to}
     * @param to     the day after the last, exclusive; absent, tomorrow (so today is included)
     * @param area   one area code; absent, every area
     * @param window how long after a recall what follows still counts, an ISO-8601 duration; absent, the configured
     *               {@code edrak.recall-value.window} (PT24H)
     */
    @GetMapping
    public RecallValue.RecallValueReport value(@RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to,
                                    @RequestParam(required = false) String area,
                                    @RequestParam(required = false) String window) {
        var caller = reader();
        var end = to == null || to.isBlank()
                ? LocalDate.now(clock.withZone(ZoneOffset.UTC)).plusDays(1) : date("to", to);
        var start = from == null || from.isBlank() ? end.minusDays(DEFAULT_DAYS) : date("from", from);
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("'from' must be before 'to' (which is exclusive).");
        }
        if (ChronoUnit.DAYS.between(start, end) > MAX_DAYS) {
            throw new IllegalArgumentException("A period is at most " + MAX_DAYS + " days.");
        }
        var within = window == null || window.isBlank() ? recallValue.defaultWindow() : window(window);
        var inArea = area == null || area.isBlank() ? null : area.strip();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("from", start.toString());
        detail.put("to", end.toString());
        detail.put("window", within.toString());
        if (inArea != null) {
            detail.put("area", inArea);
        }
        audit.recordRead(caller, ACTION_READ, OBJECT, null, null, null, detail);
        return recallValue.measure(start, end, inArea, within);
    }

    private static LocalDate date(String name, String value) {
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("'" + name + "' is a date (2026-10-06); '" + value + "' is not.");
        }
    }

    private static Duration window(String value) {
        try {
            var d = Duration.parse(value.strip());
            if (d.isNegative() || d.isZero() || d.compareTo(Duration.ofDays(30)) > 0) {
                throw new IllegalArgumentException("'window' is between a second and 30 days; got " + value + ".");
            }
            return d;
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("'window' is an ISO-8601 duration (PT24H); '" + value + "' is not.");
        }
    }

    /** A person with the validator's scope; never an agent. */
    private CallerIdentity reader() {
        var caller = callerResolver.current();
        String why = null;
        if (caller.isAgent()) {
            why = "What recall did is read by a person: it is evidence about the agents, not for them.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            why = "Reading what recall did is a validator's reading.";
        }
        if (why != null) {
            audit.recordDenied(caller, ACTION_READ, OBJECT, null, null, null, Map.of());
            throw new NotAuthorizedException(why);
        }
        return caller;
    }
}
