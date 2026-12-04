package com.isc.edrak.api;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.opportunity.OpportunityEvaluator;
import com.isc.edrak.opportunity.OpportunityService;
import com.isc.edrak.opportunity.OpportunityStore;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * From demand to business (BAIP-001 §12A; ADR-057). An opportunity is a
 * potential business EdrakQi assembles from demand Nawaar's experts named in
 * sealed directed sessions: a canonical, versioned object (D-9, decided by
 * Architecture on 14 October 2026; ADR-059) whose confirmation is a person's
 * qualification.
 *
 * <table>
 *   <tr><td>GET /api/v1/opportunities</td><td>read: the register, optionally by state</td></tr>
 *   <tr><td>GET /{ref}</td><td>read: one, in the shape of §12A.2</td></tr>
 *   <tr><td>POST /{ref}/qualify</td><td>a person with validate authority over the area: real and worth offering</td></tr>
 *   <tr><td>POST /{ref}/withdraw</td><td>a person with validate authority over the area, with a reason</td></tr>
 *   <tr><td>POST /{ref}/take-up</td><td>the agent it was offered to (Labeeb), propose scope, with its customer's words</td></tr>
 *   <tr><td>POST /{ref}/decline</td><td>the same agent, with the reason</td></tr>
 *   <tr><td>POST /{ref}/built</td><td>the builder, or a person, once the build request is acknowledged</td></tr>
 *   <tr><td>POST /evaluate</td><td>a person with validate scope asks for the candidate rule to be applied again</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/v1/opportunities")
public class OpportunityController {

    private final OpportunityService opportunities;
    private final OpportunityEvaluator evaluator;
    private final CallerIdentityResolver callerResolver;

    public OpportunityController(OpportunityService opportunities, OpportunityEvaluator evaluator,
                                 CallerIdentityResolver callerResolver) {
        this.opportunities = opportunities;
        this.evaluator = evaluator;
        this.callerResolver = callerResolver;
    }

    /**
     * The opportunity as BAIP-001 §12A.2 draws it, plus its lifecycle.
     *
     * @param version     the version a person qualified, while one stands; otherwise the latest EdrakQi proposed
     * @param experience  {@code EXP-…@version} the demand rests on
     * @param standing    that experience's standing now (PROPOSED or CONFIRMED)
     * @param pain        {@code refs}, {@code inTheirWords} (the experts' words, quoted), {@code whoSuffers}
     * @param challenges  each {@code facet} (ECD-001), {@code statement}, {@code ref}, {@code evidence}, {@code gap}
     * @param demand      counted from sealed directed sessions and business agents' sealed MCP relationships: experts, sessions, components, areas, frequency
     * @param rule        the candidate rule's verdict and its checks
     * @param versionState that version's governed state: PROPOSED (waiting for a person), CONFIRMED (qualified),
     *                    ARCHIVED (qualified, then withdrawn), REJECTED
     * @param versions    every version, newest first (on the single read only)
     */
    public record OpportunityResponse(String ref, long version, String versionState, long recordVersion, String state,
                                      String experience,
                                      String standing, List<String> foldedExperiences, String domain,
                                      List<String> areas, boolean crossDomain, String crossDomainScope,
                                      String component, Map<String, Object> pain,
                                      List<Map<String, Object>> challenges, Map<String, Object> demand,
                                      Map<String, Object> completeness, Map<String, Object> rule,
                                      List<String> outsideSuggestions, String qualifiedBy, String qualifiedAt,
                                      String qualifyNote, String capturedBy, List<String> objectives,
                                      List<String> sessions, Map<String, Object> offered, Map<String, Object> takeUp,
                                      Map<String, Object> declined, Map<String, Object> withdrawn,
                                      String buildRequest, String buildRequestedAt, Map<String, Object> built,
                                      String createdAt, String updatedAt, List<VersionResponse> versions) {
    }

    /** One version: what EdrakQi put to a person, and what was decided. */
    public record VersionResponse(long version, String state, String experience, String contentHash,
                                  Long supersedesVersion, String proposedBy, String proposedAt, String validatedBy,
                                  String validatedAt, String rejectionReason) {
    }

    /** @param version the version the person read; refused when a newer evaluation overtook it */
    public record QualifyRequest(String reason, String crossDomainScope, Long version) {
    }

    public record ReasonRequest(String reason) {
    }

    public record Quote(String session, String turnRef, String text) {
    }

    /**
     * @param reason   what the customer wants it for, in Labeeb's words
     * @param customer the customer's function or kind (a business, a person), never a name unless they agreed
     * @param quotes   the customer's own words, each from a session of Labeeb's with them
     */
    public record TakeUpRequest(String reason, String customer, List<Quote> quotes) {
    }

    public record DeclineRequest(String reason, List<Quote> quotes) {
    }

    public record BuiltRequest(String note) {
    }

    @GetMapping
    public List<OpportunityResponse> list(@RequestParam(required = false) String state) {
        var caller = callerResolver.current();
        return opportunities.list(state, caller).stream().map(o -> view(o, false)).toList();
    }

    @GetMapping("/{reference}")
    public OpportunityResponse get(@PathVariable String reference) {
        return view(opportunities.get(reference, callerResolver.current()), true);
    }

    @PostMapping("/{reference}/qualify")
    public OpportunityResponse qualify(@PathVariable String reference, @RequestBody(required = false) QualifyRequest request) {
        return view(opportunities.qualify(reference, request == null ? null : request.reason(),
                request == null ? null : request.crossDomainScope(), request == null ? null : request.version(),
                callerResolver.current()), true);
    }

    @PostMapping("/{reference}/withdraw")
    public OpportunityResponse withdraw(@PathVariable String reference, @RequestBody(required = false) ReasonRequest request) {
        return view(opportunities.withdraw(reference, request == null ? null : request.reason(),
                callerResolver.current()), true);
    }

    @PostMapping("/{reference}/take-up")
    public OpportunityResponse takeUp(@PathVariable String reference, @RequestBody TakeUpRequest request) {
        return view(opportunities.takeUp(reference, request.reason(), request.customer(), quotes(request.quotes()),
                callerResolver.current()), true);
    }

    @PostMapping("/{reference}/decline")
    public OpportunityResponse decline(@PathVariable String reference, @RequestBody DeclineRequest request) {
        return view(opportunities.decline(reference, request.reason(), quotes(request.quotes()),
                callerResolver.current()), true);
    }

    @PostMapping("/{reference}/built")
    public OpportunityResponse built(@PathVariable String reference, @RequestBody(required = false) BuiltRequest request) {
        return view(opportunities.built(reference, request == null ? null : request.note(), callerResolver.current()), true);
    }

    @PostMapping("/evaluate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> evaluate() {
        var caller = callerResolver.current();
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new RefusedException("EVALUATED_FOR_A_PERSON", 403, "A person with the validate scope asks for the "
                    + "candidate rule to be applied again; EdrakQi applies it on its own after every seal.",
                    "Nothing to do: it runs after the next seal or confirmed pain.");
        }
        evaluator.request("asked by " + caller.subject());
        return Map.of("accepted", true, "minExperts", opportunities.properties().minExperts(),
                "minCustomers", opportunities.properties().minCustomers());
    }

    private static List<OpportunityService.CustomerQuote> quotes(List<Quote> quotes) {
        return quotes == null ? List.of() : quotes.stream()
                .map(q -> new OpportunityService.CustomerQuote(q.session(), q.turnRef(), q.text())).toList();
    }

    private OpportunityResponse view(OpportunityStore.Row o, boolean detail) {
        var offered = new LinkedHashMap<String, Object>();
        offered.put("addressedTo", o.addressedTo());
        offered.put("deliveredSessions", o.deliveredSessions());
        offered.put("offeredAt", o.offeredAt());
        offered.put("acknowledgedBy", o.acknowledgedBy());
        offered.put("acknowledgedAt", o.acknowledgedAt());
        var declined = o.declinedAt() == null ? null : Map.<String, Object>of("by", String.valueOf(o.declinedBy()),
                "at", o.declinedAt(), "reason", String.valueOf(o.declineReason()));
        var withdrawn = o.withdrawnAt() == null ? null : Map.<String, Object>of("by", String.valueOf(o.withdrawnBy()),
                "at", o.withdrawnAt(), "reason", String.valueOf(o.withdrawReason()));
        Map<String, Object> built = null;
        if (o.builtAt() != null) {
            built = new LinkedHashMap<>();
            built.put("by", o.builtBy());
            built.put("at", o.builtAt());
            built.put("note", o.builtNote());
        }
        var qualifiedBy = o.qualifiedBy() == null ? null
                : (o.qualifiedFunction() == null ? "" : o.qualifiedFunction() + ":") + o.qualifiedBy();
        var versions = opportunities.versionsOf(o);
        var shown = versions.stream().filter(v -> "CONFIRMED".equals(v.state())).findFirst()
                .orElse(versions.isEmpty() ? null : versions.getFirst());
        return new OpportunityResponse(o.publicId(), shown == null ? 0 : shown.version(),
                shown == null ? null : shown.state(), o.recordVersion(), o.state().name(),
                o.experiencePublicId() + "@" + o.experienceVersion(), opportunities.standingOf(o),
                o.foldedExperiences(), o.domainCode(), o.areas(), o.crossDomain(), o.crossDomainScope(), o.component(),
                o.pain(), o.challenges(), o.demand(), detail ? opportunities.completenessOf(o) : o.completeness(),
                o.rule(), o.outsideSuggestions(), qualifiedBy, o.qualifiedAt(), o.qualifyNote(), o.capturedBy(),
                o.objectives(), o.sessions(), offered, o.takeUp(), declined, withdrawn, o.buildRequest(),
                o.buildRequestedAt(), built, o.createdAt(), o.updatedAt(),
                detail ? versions.stream().map(v -> new VersionResponse(v.version(), v.state(),
                        o.experiencePublicId() + "@" + v.experienceVersion(), v.contentHash(), v.supersedesVersion(),
                        v.proposedBy(), v.proposedAt(), v.validatedBy(), v.validatedAt(), v.rejectionReason())).toList()
                        : null);
    }
}
