package com.isc.edrak.api;

import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.aspectauthority.AspectAuthorityMapService;
import com.isc.edrak.aspectauthority.AspectAuthorityMapVersion;
import com.isc.edrak.aspectauthority.AuthorityMapPerspectives;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * The aspect authority map (ADR-068): for each readiness aspect, the capability class that approves it and the
 * function that approves it when no capability of the class is bound.
 *
 * <p>Anyone who may propose proposes a version. Confirming or rejecting one is a person's act with root authority
 * (the Knowledge Office's wildcard); an agent is refused. Only the confirmed version is ever read.
 */
@RestController
@RequestMapping("/api/v1/aspect-authority")
public class AspectAuthorityController {

    private final AspectAuthorityMapService service;
    private final CallerIdentityResolver callerResolver;
    private final AuthorityMapPerspectives perspectives;

    public AspectAuthorityController(AspectAuthorityMapService service, CallerIdentityResolver callerResolver,
                                     AuthorityMapPerspectives perspectives) {
        this.service = service;
        this.callerResolver = callerResolver;
        this.perspectives = perspectives;
    }

    private VersionResponse view(AspectAuthorityMapVersion version) {
        return VersionResponse.from(version, perspectives.knowledgeEntries(version.getId()),
                perspectives.mandatoryAreas(version.getId()));
    }

    /**
     * The confirmed map (null when none is confirmed: then no aspect has a capability authority) and the versions
     * awaiting a decision. Proposals are listed only to a caller who may read proposals.
     */
    @GetMapping
    public MapResponse current() {
        var caller = callerResolver.current();
        return new MapResponse(
                service.confirmed().map(this::view).orElse(null),
                caller.mayReadProposals()
                        ? service.proposed().stream().map(this::view).toList() : List.of(),
                CorrelationId.current());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public VersionResponse propose(@Valid @RequestBody ProposeMapRequest request) {
        var entries = request.entries().stream()
                .map(e -> new AspectAuthorityMapService.EntryCommand(e.facetCode(), e.capabilityClass(),
                        e.fallbackFunction()))
                .toList();
        return view(service.propose(entries, request.note(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/confirm")
    public VersionResponse confirm(@PathVariable String reference, @PathVariable long version,
                                   @Valid @RequestBody ValidationRequest request) {
        return view(service.confirm(reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public VersionResponse reject(@PathVariable String reference, @PathVariable long version,
                                  @Valid @RequestBody ValidationRequest request) {
        return view(service.reject(reference, version, request.reason(), callerResolver.current()));
    }

    /**
     * @param capabilityClass the class that approves the facet; omit (null) for people only
     * @param fallbackFunction a function code, or {@code AREA} for whoever confirms the experience's area
     */
    public record EntryRequest(String facetCode, String capabilityClass, String fallbackFunction) {
    }

    public record ProposeMapRequest(@NotEmpty List<EntryRequest> entries, String note) {
    }

    /** @param mandatory a legal, regulatory or safety requirement (ADR-095 §6.4); false on every version-1 entry */
    public record EntryResponse(String facetCode, String capabilityClass, String fallbackFunction, boolean mandatory) {
    }

    /**
     * @param ref              the citation form, {@code AMAP-00000001@2}
     * @param knowledgeEntries who holds knowledge authority over each kind of object (ADR-095 §4); empty on a version
     *                         without them (version 1)
     * @param mandatoryAreas   the areas whose decisions are mandatory requirements (ADR-095 §6.4); empty likewise
     */
    public record VersionResponse(String canonicalPublicId, long version, String ref, String state, String note,
                                  List<EntryResponse> entries, String proposedBy, Instant proposedAt,
                                  String confirmedBy, Instant confirmedAt, String rejectedBy, Instant rejectedAt,
                                  Instant supersededAt, String decisionReason,
                                  List<AuthorityMapPerspectives.KnowledgeEntry> knowledgeEntries,
                                  List<AuthorityMapPerspectives.MandatoryArea> mandatoryAreas) {

        static VersionResponse from(AspectAuthorityMapVersion version,
                                    List<AuthorityMapPerspectives.KnowledgeEntry> knowledgeEntries,
                                    List<AuthorityMapPerspectives.MandatoryArea> mandatoryAreas) {
            return new VersionResponse(version.getMap().getPublicId(), version.getVersion(), version.ref(),
                    version.getState().name(), version.getNote(),
                    version.getEntries().stream()
                            .map(e -> new EntryResponse(e.getFacetCode(), e.getCapabilityClass(),
                                    e.getFallbackFunction(), e.isMandatory()))
                            .toList(),
                    version.getProposedBy(), version.getProposedAt(), version.getConfirmedBy(),
                    version.getConfirmedAt(), version.getRejectedBy(), version.getRejectedAt(),
                    version.getSupersededAt(), version.getDecisionReason(), knowledgeEntries, mandatoryAreas);
        }
    }

    public record MapResponse(VersionResponse confirmed, List<VersionResponse> proposed, String correlationId) {
    }
}
