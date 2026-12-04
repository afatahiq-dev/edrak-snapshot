package com.isc.edrak.api;

import com.isc.edrak.alternative.DesignAlternatives;
import com.isc.edrak.alternative.OutcomePainLinks;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * An experience's design alternatives and the outcome that relieves a pain (V159; ADR-100 part C).
 *
 * <p>Reads take the read scope. Proposing an outcome's link to a pain takes the propose scope; choosing a design,
 * setting one aside, and confirming or rejecting a link take the validate scope, and the services narrow each to a
 * person with authority over the areas concerned, never their own proposal.
 */
@RestController
public class DesignAlternativeController {

    private final DesignAlternatives alternatives;
    private final OutcomePainLinks links;
    private final CallerIdentityResolver callers;

    public DesignAlternativeController(DesignAlternatives alternatives, OutcomePainLinks links,
                                       CallerIdentityResolver callers) {
        this.alternatives = alternatives;
        this.links = links;
        this.callers = callers;
    }

    public record Reason(String reason) {
    }

    public record ProposeLink(String painRef, Long painVersion, String statement, List<String> causedBy) {
    }

    /** The experience's alternatives, live first, each with every comparison made of it, in order. */
    @GetMapping("/api/v1/experiences/{reference}/alternatives")
    public DesignAlternatives.OfExperience alternatives(@PathVariable String reference) {
        return alternatives.forExperience(reference, callers.current());
    }

    @GetMapping("/api/v1/design-alternatives/{reference}")
    public DesignAlternatives.Alternative alternative(@PathVariable String reference) {
        var alt = alternatives.require(reference);
        var caller = callers.current();
        // As the experience's list reads it: within clearance, and a draft only for a caller who reads proposals.
        if (!DesignAlternatives.readableBy(alt, caller)) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No design alternative " + reference + ".");
        }
        return alt;
    }

    @PostMapping("/api/v1/design-alternatives/{reference}/choose")
    public DesignAlternatives.Alternative choose(@PathVariable String reference, @RequestBody Reason body) {
        return alternatives.choose(reference, body == null ? null : body.reason(), callers.current());
    }

    /**
     * A CHOSEN design approved again on its newest comparison round (ADR-103 G, audit D-3): the gate judges the newest
     * round, and manufacturing completes only when a person chose the design on it. Writes a PROPOSED DEC- for the
     * round, which a second person confirms.
     */
    @PostMapping("/api/v1/design-alternatives/{reference}/reapprove")
    public DesignAlternatives.Alternative reapprove(@PathVariable String reference, @RequestBody Reason body) {
        return alternatives.reapprove(reference, body == null ? null : body.reason(), callers.current());
    }

    @PostMapping("/api/v1/design-alternatives/{reference}/set-aside")
    public DesignAlternatives.Alternative setAside(@PathVariable String reference, @RequestBody Reason body) {
        return alternatives.setAside(reference, body == null ? null : body.reason(), callers.current());
    }

    /** Proposes that the outcome is what relieves the pain as worded in a version (its confirmed one when none). */
    @PostMapping("/api/v1/outcomes/{reference}/pains")
    @ResponseStatus(HttpStatus.CREATED)
    public OutcomePainLinks.Link proposeLink(@PathVariable String reference, @RequestBody ProposeLink body) {
        if (body == null) {
            throw new IllegalArgumentException("Name the pain (painRef) and what is true when it is gone (statement).");
        }
        return links.propose(reference, body.painRef(), body.painVersion(), body.statement(), body.causedBy(),
                callers.current());
    }

    @GetMapping("/api/v1/outcomes/{reference}/pains")
    public List<OutcomePainLinks.Link> linksOfOutcome(@PathVariable String reference) {
        return links.forOutcome(reference, callers.current());
    }

    /**
     * The outcomes that relieve a pain, confirmed first; {@code version} narrows to one wording. Within the caller's
     * clearance; a caller who does not read proposals sees the confirmed links only.
     */
    @GetMapping("/api/v1/pains/{reference}/outcomes")
    public List<OutcomePainLinks.Link> outcomesOfPain(@PathVariable String reference,
                                                     @RequestParam(required = false) Long version) {
        return links.forPain(reference, version, callers.current());
    }

    @PostMapping("/api/v1/outcome-pain-links/{reference}/confirm")
    public OutcomePainLinks.Link confirmLink(@PathVariable String reference, @RequestBody Reason body) {
        return links.confirm(reference, body == null ? null : body.reason(), callers.current());
    }

    @PostMapping("/api/v1/outcome-pain-links/{reference}/reject")
    public OutcomePainLinks.Link rejectLink(@PathVariable String reference, @RequestBody Reason body) {
        return links.reject(reference, body == null ? null : body.reason(), callers.current());
    }
}
