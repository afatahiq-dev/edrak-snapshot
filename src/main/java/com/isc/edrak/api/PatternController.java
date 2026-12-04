package com.isc.edrak.api;

import com.isc.edrak.api.dto.ProposePatternRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.pattern.ExperiencePatternService;
import com.isc.edrak.pattern.ExperiencePatternVersion;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Reusable experience patterns (specification section 12). */
@RestController
@RequestMapping("/api/v1/patterns")
public class PatternController {

    private final ExperiencePatternService patternService;
    private final McpToolService toolService;
    private final CallerIdentityResolver callerResolver;

    public PatternController(ExperiencePatternService patternService,
                             McpToolService toolService,
                             CallerIdentityResolver callerResolver) {
        this.patternService = patternService;
        this.toolService = toolService;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PatternResponse propose(
            @Valid @RequestBody ProposePatternRequest request) {
        var version = patternService.propose(request.toCommand(), callerResolver.current());
        return PatternResponse.from(version);
    }

    @PostMapping("/{reference}/versions/{version}/confirm")
    public PatternResponse confirm(@PathVariable String reference,
                                   @PathVariable long version,
                                   @Valid @RequestBody ValidationRequest request) {
        return PatternResponse.from(patternService.confirm(
                reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public PatternResponse reject(@PathVariable String reference,
                                  @PathVariable long version,
                                  @Valid @RequestBody ValidationRequest request) {
        return PatternResponse.from(patternService.reject(
                reference, version, request.reason(), callerResolver.current()));
    }

    @GetMapping("/{reference}")
    public McpToolService.PatternDetail current(@PathVariable String reference) {
        return toolService.getPattern(reference, callerResolver.current());
    }

    public record PatternResponse(String canonicalPublicId, String code, long version, String name,
                                  String summary, String applicability, List<String> capabilityRefs,
                                  List<String> principleCodes, List<String> domainCodes,
                                  String state, int authorityLevel, String ownerFunction,
                                  String classification, String contentHash, boolean contentIntact,
                                  String createdBy, String validatedBy) {

        static PatternResponse from(ExperiencePatternVersion version) {
            return new PatternResponse(
                    version.getPattern().getPublicId(),
                    version.getPattern().getCode(),
                    version.getVersion(),
                    version.getName(),
                    version.getSummary(),
                    version.getApplicability(),
                    version.getCapabilityRefs(),
                    version.getPrincipleCodes(),
                    version.getDomainCodes(),
                    version.getState().name(),
                    version.getAuthorityLevel(),
                    version.getOwnerFunction(),
                    version.getClassification().name(),
                    version.getContentHash(),
                    version.hasIntactContent(),
                    version.getCreatedBy(),
                    version.getValidatedBy());
        }
    }
}
