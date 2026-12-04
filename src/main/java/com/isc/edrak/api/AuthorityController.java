package com.isc.edrak.api;

import com.isc.edrak.api.dto.GrantAuthorityRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.governance.AuthorityAssignment;
import com.isc.edrak.governance.PersistentAuthorityService;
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

/**
 * Authority as governed memory (CC-1, sections 2 and 6.1).
 *
 * <p>There is no update route. A grant is made, and later closed; changing one
 * in place would erase the window in which a decision was taken under it, which
 * is the history this table exists to keep.
 */
@RestController
@RequestMapping("/api/v1/authority")
public class AuthorityController {

    private final PersistentAuthorityService authorityService;
    private final CallerIdentityResolver callerResolver;

    public AuthorityController(PersistentAuthorityService authorityService,
                               CallerIdentityResolver callerResolver) {
        this.authorityService = authorityService;
        this.callerResolver = callerResolver;
    }

    /** Everything in force today. */
    @GetMapping
    public List<AuthorityResponse> live() {
        return authorityService.liveAssignments().stream().map(AuthorityResponse::from).toList();
    }

    /** Every grant a function has held, lapsed and revoked ones included. */
    @GetMapping("/functions/{functionCode}")
    public List<AuthorityResponse> history(@PathVariable String functionCode) {
        return authorityService.historyFor(functionCode).stream()
                .map(AuthorityResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AuthorityResponse grant(
            @Valid @RequestBody GrantAuthorityRequest request) {
        var assignment = authorityService.grant(request.toCommand(), callerResolver.current());
        return AuthorityResponse.from(assignment);
    }

    @PostMapping("/{publicId}/revoke")
    public AuthorityResponse revoke(@PathVariable String publicId,
                                    @Valid @RequestBody ValidationRequest request) {
        return AuthorityResponse.from(authorityService.revoke(
                publicId, request.reason(), callerResolver.current()));
    }

    /**
     * @param kind {@code CONFIRM} (who decides) or {@code SUPPLY} (who owes the
     *             answer). Shown because the two read identically otherwise, and
     *             a reviewer looking at this list needs to see which separation
     *             a row belongs to.
     * @param form {@code KNOWLEDGE}, {@code DECISION} or {@code CONSTITUTIONAL}
     *             (ADR-095 §1). Recorded and shown; no authority check reads it
     *             in Phase 1.
     * @param live whether this grant is in force today. Distinct from
     *             {@code revokedAt} being null: a grant can have lapsed on its
     *             own, which is a different fact from being withdrawn.
     * @param warnings what the grant lacks under ADR-095 without being refused
     *             for it — in Phase 1, a knowledge or decision grant with no
     *             end date. Empty when there is nothing to say.
     */
    public record AuthorityResponse(String canonicalObjectId, String canonicalPublicId,
                                    String functionCode, String domainCode, int authorityLevel,
                                    String kind, String form, boolean live, String reason,
                                    String grantedBy, String grantedAt, String effectiveFrom,
                                    String effectiveTo, String revokedBy, String revokedAt,
                                    String revocationReason, List<String> warnings) {

        static final String END_DATE_MISSING = "END_DATE_MISSING";

        static AuthorityResponse from(AuthorityAssignment assignment) {
            return new AuthorityResponse(
                    assignment.getId().toString(),
                    assignment.getPublicId(),
                    assignment.getFunctionCode(),
                    assignment.getDomainCode(),
                    assignment.getAuthorityLevel(),
                    assignment.getKind().name(),
                    assignment.getForm().name(),
                    assignment.isLiveOn(java.time.LocalDate.now(java.time.ZoneOffset.UTC)),
                    assignment.getReason(),
                    assignment.getGrantedBy(),
                    assignment.getGrantedAt().toString(),
                    assignment.getEffectiveFrom().toString(),
                    assignment.getEffectiveTo() == null
                            ? null : assignment.getEffectiveTo().toString(),
                    assignment.getRevokedBy(),
                    assignment.getRevokedAt() == null
                            ? null : assignment.getRevokedAt().toString(),
                    assignment.getRevocationReason(),
                    assignment.isMissingRequiredEndDate()
                            ? List.of(END_DATE_MISSING) : List.of());
        }
    }
}
