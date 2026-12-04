package com.isc.edrak.api;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditEventRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.OwnProposals;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The own-proposal watch (ADR-095 Phase 1): the decisions a person took on what they proposed themselves, which the
 * check ({@code EDRAK_GOVERNANCE_REFUSE_OWN_PROPOSAL}), had it been on, would have refused. Each went through; this
 * is how many, and which, so the owner sees what turning the check on per domain (Phase 3) would change.
 *
 * <p>Rows of the audit record, so read as the activity log is: by a person holding {@code edrak.validate} and
 * RESTRICTED clearance, refused at the chain and again here, and the reading itself recorded.
 */
@RestController
@RequestMapping("/api/v1/governance/own-proposals")
public class OwnProposalWatchController {

    /** Ends in {@code _READ}, so retention treats it as read audit. */
    public static final String ACTION_READ = "OWN_PROPOSAL_WATCH_READ";

    private final AuditEventRepository events;
    private final AuditService audit;
    private final OwnProposals ownProposals;
    private final CallerIdentityResolver callerResolver;

    public OwnProposalWatchController(AuditEventRepository events, AuditService audit, OwnProposals ownProposals,
                                      CallerIdentityResolver callerResolver) {
        this.events = events;
        this.audit = audit;
        this.ownProposals = ownProposals;
        this.callerResolver = callerResolver;
    }

    /**
     * @param since an instant ({@code 2026-11-01T00:00:00Z}) or a date ({@code 2026-11-01}); absent, everything
     */
    @GetMapping("/watch")
    public Watch ownProposalWatch(@RequestParam(required = false) String since) {
        var caller = reader();
        var from = since(since);
        audit.recordRead(caller, ACTION_READ, OwnProposals.WOULD_REFUSE, null, null, null,
                Map.of("since", from.toString()));
        var rows = events.findTop500ByActionAndOccurredAtGreaterThanEqualOrderByOccurredAtDesc(
                        OwnProposals.WOULD_REFUSE, from).stream()
                .map(e -> {
                    var detail = e.getDetail() == null ? Map.<String, Object>of() : e.getDetail();
                    var decided = detail.get("decidedAction");
                    var areas = detail.get("areas") instanceof List<?> l
                            ? l.stream().map(String::valueOf).toList() : List.<String>of();
                    var ownAgent = detail.get("ownAgent") instanceof Boolean b ? b : null;
                    var why = detail.get("watchReason");
                    return new Row(e.getOccurredAt().toString(), e.getActor(),
                            e.getActorType() == null ? null : e.getActorType().name(),
                            decided == null ? null : decided.toString(), e.getObjectType(), e.getObjectPublicId(),
                            e.getObjectVersion(), e.getCorrelationId(), areas, ownAgent,
                            why == null ? null : why.toString());
                })
                .toList();
        return new Watch(ownProposals.refusing(), ownProposals.watching(), from.toString(),
                events.countByActionAndOccurredAtGreaterThanEqual(OwnProposals.WOULD_REFUSE, from), rows,
                ownProposals.refusingAreas(), ownProposals.minHolders(), byArea(from));
    }

    /**
     * Per area: how many decisions the check would have refused there, and whether it could refuse there now (its
     * named experts reach the minimum). Every listed area appears, watched or not; rows recorded before ADR-004
     * amendment 3 name no area and are counted in {@code count} only.
     */
    private List<AreaSummary> byArea(Instant from) {
        var counts = new TreeMap<String, Long>(ownProposals.wouldRefuseByArea(from));
        var listed = ownProposals.refusingAreas();
        listed.forEach(a -> counts.putIfAbsent(a, 0L));
        return counts.entrySet().stream().map(c -> {
            var holders = ownProposals.holders(c.getKey());
            return new AreaSummary(c.getKey(), c.getValue(), holders, holders >= ownProposals.minHolders(),
                    listed.contains(c.getKey()));
        }).toList();
    }

    private static Instant since(String s) {
        if (s == null || s.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(s.trim());
        } catch (DateTimeParseException notAnInstant) {
            try {
                return LocalDate.parse(s.trim()).atStartOfDay(ZoneOffset.UTC).toInstant();
            } catch (DateTimeParseException notADate) {
                throw new IllegalArgumentException("'since' is an instant (2026-11-01T00:00:00Z) or a date "
                        + "(2026-11-01); '" + s + "' is neither.");
            }
        }
    }

    /** As the activity log: a person with the validator's scope and RESTRICTED clearance, or nobody, on the record. */
    private CallerIdentity reader() {
        var caller = callerResolver.current();
        String why = null;
        if (caller.isAgent()) {
            why = "The own-proposal watch is read by a person: it names who decided what, from the audit record.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            why = "Reading the own-proposal watch is a validator's reading: it names every person's decisions.";
        } else if (!caller.mayRead(Classification.RESTRICTED)) {
            why = "Reading the own-proposal watch needs RESTRICTED clearance, as the activity log does.";
        }
        if (why != null) {
            audit.recordDenied(caller, ACTION_READ, OwnProposals.WOULD_REFUSE, null, null, null, Map.of());
            throw new NotAuthorizedException(why);
        }
        return caller;
    }

    /**
     * @param refusing whether the check is on now (then nothing new is watched: it refuses instead)
     * @param watching whether the watch is recording now
     * @param count    every row since, though at most the newest 500 are listed
     * @param refusingAreas the areas the check is in force in by itself (ADR-004 amendment 3); empty unless listed
     * @param minHolders    how many named experts a listed area needs before the check refuses in it
     * @param areas         per area the watch names, and every listed area
     */
    public record Watch(boolean refusing, boolean watching, String since, long count, List<Row> rows,
                        List<String> refusingAreas, int minHolders, List<AreaSummary> areas) {
    }

    /**
     * @param decidedAction the decision that went through (…_CONFIRMED, …_REJECTED)
     * @param areas         the version's areas; empty on a row recorded before ADR-004 amendment 3
     * @param ownAgent      whether the person's own agent filed it (amendment 3); null on an older row
     * @param watchReason   CHECK_OFF, or NO_SECOND_HOLDER where a listed area has too few named experts; null on an
     *                      older row
     */
    public record Row(String occurredAt, String decider, String deciderType, String decidedAction,
                      String objectType, String object, Long version, String correlationId, List<String> areas,
                      Boolean ownAgent, String watchReason) {
    }

    /**
     * @param wouldRefuse   decisions since, in this area, the check would have refused
     * @param holders       the people named its expert now
     * @param enoughHolders whether that reaches the minimum, so a listing would refuse here
     * @param listed        whether the area is listed now
     */
    public record AreaSummary(String area, long wouldRefuse, int holders, boolean enoughHolders, boolean listed) {
    }
}
