package com.isc.edrak.api;

import com.isc.edrak.api.dto.ApiError;
import com.isc.edrak.challenge.ChallengeAssessmentNotFoundException;
import com.isc.edrak.challenge.ChallengeAssessments;
import com.isc.edrak.challenge.EvidenceStance;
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
import java.util.List;

/**
 * What EdrakQi's memory said of Helix's alternatives, challenges and experiments (ADR-100 part A): each check
 * ({@code CHA-}) by the pain or the experience it is about, or by itself. References only; in each, only the records the
 * reader is cleared for. A person's read (edrak.read); an agent is refused — it is given the checks about its own
 * conversation's pains as INVESTIGATE moves, never another conversation's.
 *
 * <p>ADR-102 part B: each assessment carries its {@code evidence} (validated and advisory tallies, every stance);
 * {@code /{CHA-}/stances} reads them alone, and a person with authority over the area records their own stance on one
 * of its items (edrak.validate; the service refuses an agent and a person without that authority).
 */
@RestController
@RequestMapping("/api/v1/challenge-assessments")
public class ChallengeAssessmentController {

    private final ChallengeAssessments assessments;
    private final EvidenceStances stances;
    private final CallerIdentityResolver callerResolver;

    public ChallengeAssessmentController(ChallengeAssessments assessments, EvidenceStances stances,
                                         CallerIdentityResolver callerResolver) {
        this.assessments = assessments;
        this.stances = stances;
        this.callerResolver = callerResolver;
    }

    /** The checks of one pain ({@code pain=PAIN-…}) or one experience ({@code experience=EXP-…}), newest first. */
    @GetMapping
    public List<ChallengeAssessments.Assessment> list(@RequestParam(required = false) String pain,
                                                      @RequestParam(required = false) String experience) {
        return assessments.list(pain, experience, callerResolver.current());
    }

    /** One check. */
    @GetMapping("/{reference}")
    public ChallengeAssessments.Assessment get(@PathVariable String reference) {
        return assessments.require(reference, callerResolver.current());
    }

    /** One check's evidence: its tallies and every stance the reader is cleared for. */
    @GetMapping("/{reference}/stances")
    public EvidenceStances.Evidence stances(@PathVariable String reference) {
        return assessments.require(reference, callerResolver.current()).evidence();
    }

    /** A person with authority over the area records their own stance on an item of the check, validated at once. */
    @PostMapping("/{reference}/stances")
    public ResponseEntity<EvidenceStance> record(@PathVariable String reference,
                                                 @RequestBody EvidenceStances.PersonStance body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(stances.record(reference, body,
                callerResolver.current()));
    }

    @ExceptionHandler(ChallengeAssessmentNotFoundException.class)
    public ResponseEntity<ApiError> notFound(ChallengeAssessmentNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON).body(new ApiError(
                Instant.now(), HttpStatus.NOT_FOUND.value(), HttpStatus.NOT_FOUND.getReasonPhrase(),
                exception.getMessage(), CorrelationId.current()));
    }
}
