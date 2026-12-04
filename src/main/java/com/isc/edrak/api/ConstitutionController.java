package com.isc.edrak.api;

import com.isc.edrak.api.dto.ProposePrincipleRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The ISC Experience Constitution as governed memory (specification section 13).
 *
 * <p>Confirming a principle takes authority over the {@code constitution}
 * domain, which is deliberately not granted alongside any business domain: a
 * standard every experience answers to should not be rewritable by whoever owns
 * one of them.
 */
@RestController
@RequestMapping("/api/v1/constitution")
public class ConstitutionController {

    private final ConstitutionService constitutionService;
    private final McpToolService toolService;
    private final CallerIdentityResolver callerResolver;
    private final com.isc.edrak.constitution.OperatingConstitution operating;
    private final com.isc.edrak.governance.AuditService audit;

    public ConstitutionController(ConstitutionService constitutionService,
                                  McpToolService toolService,
                                  CallerIdentityResolver callerResolver,
                                  com.isc.edrak.constitution.OperatingConstitution operating,
                                  com.isc.edrak.governance.AuditService audit) {
        this.constitutionService = constitutionService;
        this.toolService = toolService;
        this.callerResolver = callerResolver;
        this.operating = operating;
        this.audit = audit;
    }

    /**
     * The Constitution in force, with each principle's
     * interpretation and normative test.
     *
     * <p>{@code scope=operating} lists the confirmed articles of EOC-001 in the
     * same shape (what {@code bin/constitution.py} compares a file against);
     * {@code scope=vision} lists higher management's confirmed vision
     * statements (ADR-068), each with the areas it applies to and the facets
     * its addressing evidence must carry (V108). The default is the ISC
     * Experience Constitution, as it always was. Every principle carries its
     * scope, areas ({@code ["*"]} outside vision) and expected facets (empty
     * outside vision), so one shape serves all three.
     */
    @GetMapping
    public ConstitutionListing current(
            @RequestParam(required = false) List<String> codes,
            @RequestParam(required = false) String scope) {
        var asked = scope == null ? "" : scope.trim().toLowerCase(java.util.Locale.ROOT);
        if (ConstitutionService.SCOPE_OPERATING.equals(asked) || ConstitutionService.SCOPE_VISION.equals(asked)) {
            var caller = callerResolver.current();
            var principles = constitutionService.confirmedPrinciplesInScope(asked).stream()
                    .filter(v -> caller.mayRead(v.getClassification()))
                    .filter(v -> codes == null || codes.isEmpty() || codes.contains(v.getPrinciple().getCode()))
                    .map(v -> new ListedPrinciple(v.getPrinciple().getPublicId(), v.getPrinciple().getCode(),
                            v.getVersion(), v.getTitle(), v.getInterpretation(), v.getNormativeTest(),
                            v.getAntiPatterns(), v.getAuthorityLevel(), asked, v.getAppliesTo(), v.getExpectsFacets()))
                    .toList();
            return new ConstitutionListing(principles, com.isc.edrak.observability.CorrelationId.current());
        }
        var experience = toolService.getConstitution(codes, callerResolver.current());
        return new ConstitutionListing(experience.principles().stream()
                .map(p -> new ListedPrinciple(p.canonicalPublicId(), p.code(), p.version(), p.title(),
                        p.interpretation(), p.normativeTest(), p.antiPatterns(), p.authorityLevel(),
                        ConstitutionService.SCOPE_EXPERIENCE, List.of(com.isc.edrak.constitution.ConstitutionVersion.ALL_AREAS),
                        List.of()))
                .toList(), experience.correlationId());
    }

    /** The confirmed principles of one constitution. */
    public record ConstitutionListing(List<ListedPrinciple> principles, String correlationId) {
    }

    /**
     * One confirmed principle as {@link #current} lists it: what {@code get_constitution} returns for a principle,
     * with its scope, the areas it applies to and, for a vision statement, the facets its addressing evidence must
     * carry besides {@code vision:<code>}.
     */
    public record ListedPrinciple(String canonicalPublicId, String code, long version, String title,
                                  String interpretation, String normativeTest, List<String> antiPatterns,
                                  int authorityLevel, String scope, List<String> areas, List<String> expectsFacets) {
    }

    /**
     * EOC-001, the Operating Constitution (BAIP-001 §11 step 2): the text, its
     * edition and the sha256 of the text, which a business agent acknowledges
     * when it opens a directed session. The hash is of the UTF-8 bytes of
     * {@code text} exactly as returned, so an agent can check it itself.
     *
     * <p>A caller not cleared for every article is refused rather than served
     * part of the document: a partial text would carry a hash that names no
     * constitution anyone adopted.
     */
    @GetMapping("/operating")
    public OperatingConstitutionResponse operating() {
        var caller = callerResolver.current();
        var snapshot = operating.current().orElseThrow(() -> new com.isc.edrak.governance.RefusedException(
                "EOC_NOT_ADOPTED", 404,
                "No article of the Operating Constitution (EOC-001) is confirmed, so there is no version to acknowledge.",
                "The Knowledge Office applies docs/constitution/operating-constitution.json with "
                        + "bin/constitution.py apply --confirm."));
        if (!caller.mayRead(snapshot.classification())) {
            throw new com.isc.edrak.governance.RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 403,
                    "The Operating Constitution is classified " + snapshot.classification()
                            + " and this credential is cleared to " + caller.clearance() + ".",
                    "Use a credential cleared to " + snapshot.classification() + "; the identity provider issues it.");
        }
        audit.recordRead(caller, "OPERATING_CONSTITUTION_READ", com.isc.edrak.governance.AuditService.OBJECT_PRINCIPLE_VERSION,
                null, snapshot.ref(), null, java.util.Map.of("sha256", snapshot.sha256()));
        return new OperatingConstitutionResponse(snapshot.document(), snapshot.version(), snapshot.ref(),
                snapshot.sha256(), snapshot.text(), snapshot.articles(), snapshot.adoptedAt(),
                com.isc.edrak.observability.CorrelationId.current());
    }

    /**
     * @param sha256 hex sha256 of the UTF-8 bytes of {@code text}
     * @param ref    the citation form, {@code EOC-001@1.0}
     */
    public record OperatingConstitutionResponse(String document, String version, String ref, String sha256,
                                                String text,
                                                List<com.isc.edrak.constitution.OperatingConstitution.Article> articles,
                                                java.time.Instant adoptedAt, String correlationId) {
    }

    /**
     * Principle versions awaiting a decision. Only a caller entitled to
     * proposals sees them; reading a draft of the Constitution is not reading
     * the Constitution. Within that, a draft classified above the caller is
     * left out, as a confirmed one is from {@link #current}. Every scope's
     * drafts are listed, vision statements among them, each with its scope.
     */
    @GetMapping("/proposed")
    public List<PrincipleResponse> proposed() {
        var caller = callerResolver.current();
        if (!caller.mayReadProposals()) {
            throw new com.isc.edrak.governance.NotAuthorizedException(
                    "Reading proposed principles needs the propose or validate scope.");
        }
        return constitutionService.proposedPrinciples(caller).stream().map(PrincipleResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PrincipleResponse propose(
            @Valid @RequestBody ProposePrincipleRequest request) {
        var version = constitutionService.propose(request.toCommand(), callerResolver.current());
        return PrincipleResponse.from(version);
    }

    @PostMapping("/{reference}/versions/{version}/confirm")
    public PrincipleResponse confirm(@PathVariable String reference,
                                     @PathVariable long version,
                                     @Valid @RequestBody ValidationRequest request) {
        return PrincipleResponse.from(constitutionService.confirm(
                reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public PrincipleResponse reject(@PathVariable String reference,
                                    @PathVariable long version,
                                    @Valid @RequestBody ValidationRequest request) {
        return PrincipleResponse.from(constitutionService.reject(
                reference, version, request.reason(), callerResolver.current()));
    }

    /**
     * One principle version, including proposals awaiting a decision. {@code effectiveFrom} is the day it takes
     * effect, empty for at once: a version the owner enacts takes effect after its notice (ADR-095 ruling 2), and
     * until then the version it supersedes is the one {@link #current} lists.
     */
    public record PrincipleResponse(String canonicalPublicId, String code, long version,
                                    String title, String interpretation, String normativeTest,
                                    List<String> antiPatterns, String state, int authorityLevel,
                                    String ownerFunction, String classification,
                                    String contentHash, boolean contentIntact,
                                    String createdBy, String validatedBy, String scope, String edition,
                                    List<String> areas, List<String> expectsFacets,
                                    java.time.LocalDate effectiveFrom) {

        static PrincipleResponse from(com.isc.edrak.constitution.ConstitutionVersion version) {
            return new PrincipleResponse(
                    version.getPrinciple().getPublicId(),
                    version.getPrinciple().getCode(),
                    version.getVersion(),
                    version.getTitle(),
                    version.getInterpretation(),
                    version.getNormativeTest(),
                    version.getAntiPatterns(),
                    version.getState().name(),
                    version.getAuthorityLevel(),
                    version.getOwnerFunction(),
                    version.getClassification().name(),
                    version.getContentHash(),
                    version.hasIntactContent(),
                    version.getCreatedBy(),
                    version.getValidatedBy(),
                    version.getPrinciple().getScope(),
                    version.getEdition(),
                    version.getAppliesTo(),
                    version.getExpectsFacets(),
                    version.getEffectiveFrom());
        }
    }
}
