package com.isc.edrak.api;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.SuggestionKind;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Helix's suggestions, read-only (owner, 18 October 2026: "keep Helix's ideas out of the owner's review list").
 *
 * <p>A suggestion ({@code SUG-########}) is a pain, an experience or a piece of knowledge Helix thinks people may
 * have or need. It is nobody's testimony and is never confirmed: there is no act here, and none anywhere. It reaches
 * the record only when a person says it in their own words and an agent proposes those words citing it; then the
 * PAIN- or EXP- proposed is in {@code resultingRefs}, and is decided like any other proposal.
 *
 * <p>Read by whoever takes part in proposing or deciding ({@code edrak.propose} or {@code edrak.validate}), as
 * drafts are; the register omits what is above the caller's clearance. The register audits each read.
 */
@RestController
@RequestMapping("/api/v1/helix-suggestions")
public class HelixSuggestionController {

    public static final String OBJECT = "HELIX_SUGGESTION";
    public static final String ACTION_LIST_READ = "HELIX_SUGGESTIONS_READ";
    public static final String ACTION_READ = "HELIX_SUGGESTION_READ";

    private final ObjectProvider<HelixSuggestionRegister> register;
    private final AuditService audit;
    private final CallerIdentityResolver callerResolver;

    public HelixSuggestionController(ObjectProvider<HelixSuggestionRegister> register, AuditService audit,
                                     CallerIdentityResolver callerResolver) {
        this.register = register;
        this.audit = audit;
        this.callerResolver = callerResolver;
    }

    /**
     * Suggestions, narrowed by area, experience, kind, words and the pain they speak to ({@code pain}, a PAIN-: with
     * kind REPAIR, how experiences elsewhere that failed the same way were repaired; with ADAPTATION, how one of them
     * adapts here). {@code limit} defaults to the register's (at most 200 here).
     */
    @GetMapping
    public List<SuggestionResponse> list(@RequestParam(required = false) String area,
                                         @RequestParam(required = false) String experience,
                                         @RequestParam(required = false) SuggestionKind kind,
                                         @RequestParam(required = false) String text,
                                         @RequestParam(required = false) Integer limit,
                                         @RequestParam(required = false) String pain,
                                         @RequestParam(required = false) Long offset) {
        var caller = reader();
        var bounded = limit == null ? null : Math.max(1, Math.min(limit, 200));
        if (offset != null && offset < 0) {
            throw new IllegalArgumentException("offset must be 0 or more.");
        }
        var found = register().list(new HelixSuggestionRegister.Filter(blankToNull(area), blankToNull(experience),
                kind, blankToNull(text), bounded, blankToNull(pain), offset), caller);
        return found.stream().map(SuggestionResponse::from).toList();
    }

    /** How many suggestions the same filter holds in all (25 November 2026: the console pages them). */
    @GetMapping("/count")
    public java.util.Map<String, Long> count(@RequestParam(required = false) String area,
                                             @RequestParam(required = false) String experience,
                                             @RequestParam(required = false) SuggestionKind kind,
                                             @RequestParam(required = false) String text,
                                             @RequestParam(required = false) String pain) {
        var caller = reader();
        return java.util.Map.of("total", register().count(new HelixSuggestionRegister.Filter(blankToNull(area),
                blankToNull(experience), kind, blankToNull(text), null, blankToNull(pain)), caller));
    }

    /** One suggestion, with how people answered it and what was proposed from their words. */
    @GetMapping("/{ref}")
    public SuggestionResponse one(@PathVariable String ref) {
        var caller = reader();
        var found = register().require(ref.strip(), caller);
        return SuggestionResponse.from(found);
    }

    private CallerIdentity reader() {
        var caller = callerResolver.current();
        if (!caller.mayReadProposals()) {
            throw new NotAuthorizedException("Helix's suggestions are read by those who propose or decide; "
                    + "they are not what the enterprise knows.");
        }
        return caller;
    }

    private HelixSuggestionRegister register() {
        var r = register.getIfAvailable();
        if (r == null) {
            throw new IllegalStateException("Helix's suggestions are not kept on this instance yet.");
        }
        return r;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /**
     * One suggestion as read. {@code text} is Helix's sentence, never a person's; {@code affirmedBy} and
     * {@code declinedBy} count distinct people, {@code notHeardBy} the times it was raised and nobody answered;
     * {@code resultingRefs} the PAIN-/EXP- proposed from people's own words citing it; {@code legacyRef} the
     * PAIN-/EXP- it was moved from on 18 October 2026, when it was.
     */
    public record SuggestionResponse(String ref, String kind, String areaCode, String experienceRef,
                                     String enrichmentRef, String text, String language, Map<String, Object> detail,
                                     List<String> seenIn, String classification, int affirmedBy, int declinedBy,
                                     int notHeardBy, List<String> resultingRefs, String legacyRef,
                                     Instant createdAt) {

        static SuggestionResponse from(HelixSuggestionView v) {
            return new SuggestionResponse(v.ref(), v.kind() == null ? null : v.kind().name(), v.areaCode(),
                    v.experienceRef(), v.enrichmentRef(), v.text(), v.language(), v.detail(), v.seenIn(),
                    v.classification() == null ? null : v.classification().name(), v.affirmedBy(), v.declinedBy(),
                    v.notHeardBy(), v.resultingRefs(), v.legacyRef(), v.createdAt());
        }
    }
}
