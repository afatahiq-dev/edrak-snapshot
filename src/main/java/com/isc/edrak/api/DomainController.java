package com.isc.edrak.api;

import com.isc.edrak.common.Classification;
import com.isc.edrak.domain.DomainBreakdown;
import com.isc.edrak.domain.DomainKind;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.domain.KnowledgeDomainVersion;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * The governed domain vocabulary over REST (ADR-027, ADR-029).
 *
 * <p>Until now a domain could be governed only by a migration, which is the
 * wrong instrument for a governance act: it has no caller, no scope check and
 * no audit row, and it makes every environment's vocabulary an engineering
 * artefact. C1's corpus brings domains the pilot never had, and each needs a
 * person to define it and a validator to confirm it — the same shape as
 * authority, which already has this route.
 *
 * <p>Proposing takes the propose scope. Confirming takes the validate scope
 * and a human identity, enforced in the service, because confirming a domain
 * decides who may confirm everything filed under it.
 *
 * <p>The breakdown is read-only: a domain's services, transaction patterns,
 * experiences, pains and personas, with the expert's words and how much of it
 * is confirmed ({@link DomainBreakdown}).
 */
@RestController
@RequestMapping("/api/v1/domains")
public class DomainController {

    private final DomainRegistryService registry;
    private final DomainBreakdown breakdown;
    private final CallerIdentityResolver callerResolver;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final tools.jackson.databind.ObjectMapper json = new tools.jackson.databind.ObjectMapper();

    public DomainController(DomainRegistryService registry, DomainBreakdown breakdown,
                            CallerIdentityResolver callerResolver) {
        this(registry, breakdown, callerResolver, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DomainController(DomainRegistryService registry, DomainBreakdown breakdown,
                            CallerIdentityResolver callerResolver, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.registry = registry;
        this.breakdown = breakdown;
        this.callerResolver = callerResolver;
        this.jdbc = jdbc;
    }

    /** Every confirmed domain, with its kind and who may confirm in it. */
    @GetMapping
    public List<DomainResponse> confirmed() {
        return registry.confirmedDomains().stream().map(DomainResponse::from).toList();
    }

    /**
     * The domains waiting for a decision (the owner, 28 November 2026: "I didn't find where to approve it"): the newest
     * PROPOSED version of each, newest first, with whether Helix may confirm it and what Helix judged of it when it was
     * asked (DOMAIN_DEFINITION). After them, older proposals left behind a confirmed version, with {@code overtakenBy}
     * naming it (29 November 2026). A person with authority over every domain confirms or rejects here.
     */
    @GetMapping("/proposed")
    public List<ProposedDomain> proposed() {
        var waiting = new java.util.ArrayList<ProposedDomain>();
        for (var v : registry.awaitingDecision()) {
            var code = v.getDomain().getCode();
            var helix = helixOn(v.getDomain().getPublicId(), v.getVersion());
            waiting.add(new ProposedDomain(DomainResponse.from(v), v.getCreatedBy(), v.getCreatedAt().toString(),
                    registry.helixMayConfirm(code, v.getVersion()), helix, null));
        }
        // Older proposals stuck behind a confirmed version (29 November 2026): a person rejects them here.
        for (var o : registry.overtakenProposals()) {
            var v = o.proposal();
            waiting.add(new ProposedDomain(DomainResponse.from(v), v.getCreatedBy(), v.getCreatedAt().toString(),
                    false, helixOn(v.getDomain().getPublicId(), v.getVersion()), o.confirmedVersion()));
        }
        return waiting;
    }

    /** What Helix was asked of one domain version and answered, newest ask first; null when never asked. */
    private HelixJudgement helixOn(String domainRef, long version) {
        if (jdbc == null) {
            return null;
        }
        var rows = jdbc.query("""
                select r.public_id, r.status, r.failure, r.requested_at, s.weight::text, s.seen_in::text
                from enrichment_request r
                left join enrichment_suggestion s on s.request_id = r.id and s.object_kind = 'DOMAIN'
                where r.kind = 'DOMAIN_DEFINITION' and r.input->>'domainRef' = ? and r.input->>'domainVersion' = ?
                order by r.requested_at desc limit 1""", (rs, i) -> {
            Map<String, Object> weight = rs.getString(5) == null ? Map.of() : readMap(rs.getString(5));
            return new HelixJudgement(rs.getString(1), rs.getString(2), rs.getString(3),
                    rs.getTimestamp(4).toInstant().toString(),
                    weight.get("real") instanceof Boolean b ? b : null,
                    weight.get("reason") instanceof String r ? r : null,
                    weight.get("commonName") instanceof String c ? c : null,
                    rs.getString(6) == null ? List.of() : readList(rs.getString(6)),
                    Boolean.TRUE.equals(weight.get("confirmed")));
        }, domainRef, String.valueOf(version));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String text) {
        try {
            return json.readValue(text, Map.class);
        } catch (RuntimeException unreadable) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<Object> readList(String text) {
        try {
            return json.readValue(text, List.class);
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    /**
     * The domain broken down: its service landscape as far as the caller may
     * read it. 404 for a code nobody governs, or one the caller is not cleared
     * to read.
     */
    @GetMapping("/{code}/breakdown")
    public DomainBreakdown.Breakdown breakdown(@PathVariable String code) {
        return breakdown.of(code, callerResolver.current());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DomainResponse propose(@Valid @RequestBody ProposeDomainRequest request) {
        var version = registry.propose(request.code(), request.name(), request.description(),
                request.aliases() == null ? List.of() : request.aliases(),
                request.confirmationAuthorities(),
                request.kind() == null ? DomainKind.BUSINESS : request.kind(),
                request.classification() == null ? Classification.INTERNAL : request.classification(),
                request.ownerFunction(), request.effectiveFrom(), callerResolver.current());
        return DomainResponse.from(version);
    }

    @PostMapping("/{code}/versions/{version}/confirm")
    public DomainResponse confirm(@PathVariable String code, @PathVariable long version) {
        return DomainResponse.from(registry.confirm(code, version, callerResolver.current()));
    }

    /** A person rejects a proposed domain version, saying why; the same authority as confirming. */
    @PostMapping("/{code}/versions/{version}/reject")
    public DomainResponse reject(@PathVariable String code, @PathVariable long version,
                                 @RequestBody(required = false) RejectDomainRequest request) {
        return DomainResponse.from(registry.reject(code, version, request == null ? null : request.reason(),
                callerResolver.current()));
    }

    public record RejectDomainRequest(String reason) {
    }

    /**
     * A domain waiting for a decision: its definition as proposed, who proposed it and when, whether Helix's judgement
     * could confirm it (a new BUSINESS domain), and Helix's judgement when it was asked. {@code overtakenBy}: the newer
     * confirmed version an old proposal was left behind, null otherwise; such a proposal is only to be rejected.
     */
    public record ProposedDomain(DomainResponse domain, String proposedBy, String proposedAt,
                                 boolean helixMayConfirm, HelixJudgement helix, Long overtakenBy) {
    }

    /**
     * What Helix answered of a proposed domain: the ask ({@code ENR-}) and its status (PENDING, RUNNING, ANSWERED,
     * FAILED…), its failure, and when answered whether it judged it a real area of business, why, its usual name and
     * where it is practised; {@code confirmed} when that judgement confirmed it.
     */
    public record HelixJudgement(String enrichmentRef, String status, String failure, String askedAt, Boolean real,
                                 String reason, String commonName, List<Object> seenIn, boolean confirmed) {
    }

    /**
     * @param kind BUSINESS unless the domain holds knowledge about a system
     *             (ADR-029); a SYSTEM domain's objects are confirmed by
     *             technical authority and never returned to a business question
     */
    public record ProposeDomainRequest(
            @NotBlank String code,
            @NotBlank String name,
            @NotBlank String description,
            List<String> aliases,
            @NotEmpty List<String> confirmationAuthorities,
            DomainKind kind,
            Classification classification,
            String ownerFunction,
            LocalDate effectiveFrom) {
    }

    public record DomainResponse(String canonicalPublicId, String code, long version, String name,
                                 String description, List<String> aliases,
                                 List<String> confirmationAuthorities, String kind, String state,
                                 int authorityLevel, String classification, String ownerFunction,
                                 String effectiveFrom, String validatedBy, String confirmationBasis,
                                 String confirmationRef) {

        static DomainResponse from(KnowledgeDomainVersion version) {
            return new DomainResponse(
                    version.getDomain().getPublicId(),
                    version.getDomain().getCode(),
                    version.getVersion(),
                    version.getName(),
                    version.getDescription(),
                    version.getAliases(),
                    version.getConfirmationAuthorities(),
                    version.getKind().name(),
                    version.getState().name(),
                    version.getAuthorityLevel(),
                    version.getClassification().name(),
                    version.getOwnerFunction(),
                    version.getEffectiveFrom() == null ? null : version.getEffectiveFrom().toString(),
                    version.getValidatedBy(),
                    version.getConfirmationBasis(),
                    version.getConfirmationRef());
        }
    }
}
