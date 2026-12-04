package com.isc.edrak.api;

import com.isc.edrak.governance.evidence.DecisionEvidenceReader;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * What each confirm or reject of an object had in front of it (ADR-095 §2, Phase 1): supporting and contradicting
 * evidence, confidence, the reason given and whether it answered a contradiction. Read only; there is no write verb,
 * the record is written by the decision itself.
 *
 * <p>Not {@code /api/v1/decisions}, which is the decision register (DEC-…).
 */
@RestController
@RequestMapping("/api/v1/decision-records")
public class DecisionEvidenceController {

    private final DecisionEvidenceReader reader;
    private final CallerIdentityResolver callerResolver;

    public DecisionEvidenceController(DecisionEvidenceReader reader, CallerIdentityResolver callerResolver) {
        this.reader = reader;
        this.callerResolver = callerResolver;
    }

    /**
     * @param object  the object's public id: {@code PAIN-…}, {@code KN-…}, {@code EXP-…}, …
     * @param version one version only; absent for all of them
     */
    @GetMapping
    public List<DecisionEvidenceReader.Entry> of(@RequestParam String object,
                                                 @RequestParam(required = false) Long version) {
        return reader.of(object, version, callerResolver.current());
    }
}
