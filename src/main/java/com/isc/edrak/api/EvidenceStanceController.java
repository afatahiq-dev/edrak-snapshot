package com.isc.edrak.api;

import com.isc.edrak.api.dto.ApiError;
import com.isc.edrak.challenge.EvidenceStance;
import com.isc.edrak.challenge.EvidenceStanceNotFoundException;
import com.isc.edrak.challenge.EvidenceStances;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * The stances evidence takes toward hypotheses (ADR-102 part B; V163, EVS-): per pain version, the pain's own and each
 * Helix suggestion's, with the validated and advisory tallies; and a person with authority over the area validating or
 * rejecting what a model said. Reads are a person's (edrak.read; an agent is refused); deciding is edrak.validate, and
 * the service refuses an agent and a person without authority over the area.
 */
@RestController
@RequestMapping("/api/v1/evidence-stances")
public class EvidenceStanceController {

    private final EvidenceStances stances;
    private final CallerIdentityResolver callerResolver;

    public EvidenceStanceController(EvidenceStances stances, CallerIdentityResolver callerResolver) {
        this.stances = stances;
        this.callerResolver = callerResolver;
    }

    /** The hypotheses about one pain version and the evidence toward each ({@code pain=PAIN-…&version=n}). */
    @GetMapping
    public EvidenceStances.PainEvidence forPain(@RequestParam String pain, @RequestParam long version) {
        return stances.forPain(pain, version, callerResolver.current());
    }

    /** Why a stance is validated or rejected: a {@code StanceReason.Validation} code. */
    public record Decision(String reason) {
    }

    /** A model's advisory stance, validated: from here it counts. */
    @PostMapping("/{reference}/validate")
    public EvidenceStance validate(@PathVariable String reference, @RequestBody(required = false) Decision body) {
        return stances.validate(reference, body == null ? null : body.reason(), callerResolver.current());
    }

    /** A model's advisory stance, rejected: it never counts. */
    @PostMapping("/{reference}/reject")
    public EvidenceStance reject(@PathVariable String reference, @RequestBody(required = false) Decision body) {
        return stances.reject(reference, body == null ? null : body.reason(), callerResolver.current());
    }

    @ExceptionHandler(EvidenceStanceNotFoundException.class)
    public ResponseEntity<ApiError> notFound(EvidenceStanceNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON).body(new ApiError(
                Instant.now(), HttpStatus.NOT_FOUND.value(), HttpStatus.NOT_FOUND.getReasonPhrase(),
                exception.getMessage(), CorrelationId.current()));
    }
}
