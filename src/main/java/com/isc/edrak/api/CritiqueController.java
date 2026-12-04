package com.isc.edrak.api;

import com.isc.edrak.critic.CritiqueReport;
import com.isc.edrak.critic.ExperienceCritic;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The Experience Critic over HTTP (specification sections 13 and 22, M9).
 *
 * <p>A critique is a POST because it records one: section 22 asks for findings
 * with evidence, and evidence that is recomputed on every read is evidence of
 * nothing in particular. What was flagged, against which confirmed principles,
 * and when, is the record that makes "was this approved knowing that?"
 * answerable later.
 *
 * <p>Because it records one, it takes the propose scope, and a version the
 * caller may not read answers exactly as a version that does not exist.
 */
@RestController
@RequestMapping("/api/v1/experiences")
public class CritiqueController {

    private final ExperienceCritic critic;
    private final CallerIdentityResolver callerResolver;

    public CritiqueController(ExperienceCritic critic, CallerIdentityResolver callerResolver) {
        this.critic = critic;
        this.callerResolver = callerResolver;
    }

    /**
     * Critiques an experience against the Constitution as it currently stands.
     *
     * <p>{@code version} critiques an exact version, including a proposal. That
     * is the useful case: findings matter most while the design can still
     * change.
     */
    @PostMapping("/{reference}/critique")
    public CritiqueReport critique(@PathVariable String reference,
                                   @RequestParam(required = false) Long version) {
        return critic.critique(reference, version, callerResolver.current());
    }

    /** Earlier critiques, newest first. */
    @GetMapping("/{reference}/critiques")
    public List<CritiqueReport> history(@PathVariable String reference) {
        return critic.history(reference, callerResolver.current());
    }
}
