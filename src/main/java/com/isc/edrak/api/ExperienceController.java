package com.isc.edrak.api;

import com.isc.edrak.api.dto.ExperienceResponse;
import com.isc.edrak.api.dto.ProposeExperienceRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.SimilarExperienceQuery;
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
 * The experience repository over HTTP (specification section 12).
 *
 * <p>Governed exactly as knowledge is: proposing is open to anyone holding the
 * propose scope, agents included, and confirming takes validation authority
 * over the experience's domains (ADR-004).
 */
@RestController
@RequestMapping("/api/v1/experiences")
public class ExperienceController {

    private final ExperienceLifecycleService lifecycleService;
    private final ExperienceRecallService recallService;
    private final com.isc.edrak.mcp.McpToolService toolService;
    private final com.isc.edrak.limits.RecallRateLimiter rateLimiter;
    private final CallerIdentityResolver callerResolver;

    public ExperienceController(ExperienceLifecycleService lifecycleService,
                                ExperienceRecallService recallService,
                                com.isc.edrak.mcp.McpToolService toolService,
                                com.isc.edrak.limits.RecallRateLimiter rateLimiter,
                                CallerIdentityResolver callerResolver) {
        this.lifecycleService = lifecycleService;
        this.recallService = recallService;
        this.toolService = toolService;
        this.rateLimiter = rateLimiter;
        this.callerResolver = callerResolver;
    }

    /** No experience without a pain (11 December 2026); absent only where no context wires it. */
    private com.isc.edrak.experience.PainFirst painFirst;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPainFirst(com.isc.edrak.experience.PainFirst painFirst) {
        this.painFirst = painFirst;
    }

    /**
     * The live experiences with no pain on the record (the owner's rule, 11 December 2026): held until their pain is
     * found. Public ids only, of the experiences this reader may see.
     */
    @GetMapping("/without-pain")
    public List<String> withoutPain() {
        return painFirst == null ? List.of() : painFirst.withoutPain(callerResolver.current());
    }

    /**
     * Proposes an experience. Proposing against an existing code adds a version
     * to that experience rather than creating a rival one.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ExperienceResponse propose(
            @Valid @RequestBody ProposeExperienceRequest request) {
        var version = lifecycleService.propose(request.toCommand(), callerResolver.current());
        return ExperienceResponse.from(version, capabilityWarnings(version));
    }

    /** ADR-086: what the register says about the capabilities named; confirming refuses an unknown one. */
    private com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityStandings(com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings) {
        this.capabilityStandings = capabilityStandings;
    }

    private java.util.List<String> capabilityWarnings(com.isc.edrak.experience.ExperienceVersion version) {
        return capabilityStandings == null ? java.util.List.of() : capabilityStandings.warnings(version.getCapabilityRefs());
    }

    @PostMapping("/{reference}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ExperienceResponse proposeNewVersion(
            @PathVariable String reference,
            @Valid @RequestBody ProposeExperienceRequest request) {
        var version = lifecycleService.proposeNewVersion(
                reference, request.toCommand(), callerResolver.current());
        return ExperienceResponse.from(version, capabilityWarnings(version));
    }

    /** Confirming supersedes the incumbent in the same transaction. */
    @PostMapping("/{reference}/versions/{version}/confirm")
    public ExperienceResponse confirm(@PathVariable String reference,
                                      @PathVariable long version,
                                      @Valid @RequestBody ValidationRequest request) {
        // The flag is forwarded, and that is what makes the evidence gate a gate.
        // ValidationRequest has always carried acceptUnresolvedEvidence and the
        // console has always posted it for every object kind; this method bound
        // it and dropped it, so a second press arrived and did nothing. A gate
        // whose only way through is unreachable is a wall.
        return ExperienceResponse.from(lifecycleService.confirm(
                reference, version, request.reason(), request.acceptsUnresolvedEvidence(),
                callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public ExperienceResponse reject(@PathVariable String reference,
                                     @PathVariable long version,
                                     @Valid @RequestBody ValidationRequest request) {
        return ExperienceResponse.from(lifecycleService.reject(
                reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/archive")
    public ExperienceResponse archive(@PathVariable String reference,
                                      @PathVariable long version,
                                      @Valid @RequestBody ValidationRequest request) {
        return ExperienceResponse.from(lifecycleService.archive(
                reference, version, request.reason(), callerResolver.current()));
    }

    /**
     * Every confirmed experience, for an operator view.
     *
     * <p>Declared before {@code /{reference}} so the literal path is not
     * swallowed by the wildcard, and kept distinct from {@code /similar}, which
     * answers a question. This one just lists.
     */
    @GetMapping
    public List<ExperienceRecallService.SimilarExperience> list(
            @RequestParam(required = false, defaultValue = "false") boolean includeProposed) {
        return recallService.visibleExperiences(includeProposed, callerResolver.current());
    }

    /**
     * Everything about one experience, in one read: the definition, the
     * patterns and principles it stands on, the decisions and learnings filed
     * against it, and — on request — its history. The same assembly the MCP
     * {@code get_experience} tool returns, so the console and an agent see
     * one shape.
     */
    @GetMapping("/{reference}/detail")
    public com.isc.edrak.mcp.McpToolService.ExperienceDetail detail(
            @PathVariable String reference,
            @RequestParam(required = false, defaultValue = "false") boolean includeProposed,
            @RequestParam(required = false) List<String> include) {
        return toolService.getExperience(reference, includeProposed,
                include == null ? List.of("ALL") : include, callerResolver.current());
    }

    /** The current confirmed definition, by code or public id. */
    @GetMapping("/{reference}")
    public ExperienceRecallService.SimilarExperience current(@PathVariable String reference) {
        return recallService.confirmed(reference, callerResolver.current());
    }

    /**
     * Similar-experience recall — the M7 definition of done.
     *
     * <p>Ordered best first, each with the factor breakdown that produced its
     * score, so a caller can see whether a match is structural or merely
     * verbal (section 11.1).
     */
    @GetMapping("/similar")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Similar experiences, best first, each with its factor breakdown.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
            description = "The caller recalled faster than their credential allows (edrak.limits.recall). "
                    + "Retry-After says when a permit exists; the refusal is audited as RECALL_RATE_LIMITED.",
            content = @io.swagger.v3.oas.annotations.media.Content(mediaType = "application/json",
                    schema = @io.swagger.v3.oas.annotations.media.Schema(
                            ref = "#/components/schemas/ApiError")))
    public List<ExperienceRecallService.SimilarExperience> findSimilar(
            @RequestParam(required = false) String question,
            @RequestParam(required = false) String reference,
            @RequestParam(required = false) List<String> capabilities,
            @RequestParam(required = false) List<String> personas,
            @RequestParam(required = false) List<String> principles,
            @RequestParam(required = false) List<String> domains,
            @RequestParam(required = false, defaultValue = "10") int limit) {

        var caller = callerResolver.current();
        rateLimiter.acquire(caller, "rest:experiences.similar");
        return recallService.findSimilar(new SimilarExperienceQuery(
                question, reference, capabilities, personas, principles, domains, limit),
                caller);
    }
}
