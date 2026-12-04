package com.isc.edrak.critic;

import com.isc.edrak.common.QuotedData;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One thing a check noticed, before it is stored (section 22, M9: violations
 * flagged "with evidence").
 *
 * <p>Two severities, and the difference matters. A VIOLATION is a breach the
 * critic can demonstrate: the budget is exceeded by this much, this outcome is
 * collected twice. An ADVISORY is something the critic cannot decide but an
 * author should look at — most often because the assembly is silent where the
 * principle needs it to speak, and silence is not compliance.
 *
 * <p>{@code evidence} is what makes a finding refutable. A finding naming a
 * principle and nothing else is an accusation; one carrying the steps, the
 * outcomes and the numbers is something an author can check, act on, or show
 * to be wrong.
 */
public record CritiqueFindingDraft(
        String principleCode,
        String code,
        Severity severity,
        String stepKey,
        String message,
        Map<String, Object> evidence) {

    public enum Severity {
        /** Demonstrably breached, with the evidence to show it. */
        VIOLATION,
        /** Cannot be decided mechanically, and should not pass unremarked. */
        ADVISORY
    }

    /** Longest step key, outcome, capability or code a finding quotes before cutting it. */
    static final int QUOTED_LIMIT = 200;

    /**
     * A step key, an outcome, a capability reference or an experience code, as
     * a finding's message names it. Every one of those was written by whoever
     * proposed the assembly or the experience, and the message is the critic's
     * own sentence that reaches agents (the critique, a CONSTITUTION_CONCERN);
     * set in a JSON string the words stay on one line and inside their quotes.
     */
    static String quoted(String words) {
        return QuotedData.json(words, QUOTED_LIMIT);
    }

    /** Several of them, each quoted, comma-separated. */
    static String quoted(Collection<String> words) {
        return String.join(", ", words.stream().map(CritiqueFindingDraft::quoted).toList());
    }

    public static CritiqueFindingDraft violation(String principleCode, String code, String stepKey,
                                                 String message, Map<String, Object> evidence) {
        return new CritiqueFindingDraft(principleCode, code, Severity.VIOLATION, stepKey, message,
                evidence == null ? Map.of() : new LinkedHashMap<>(evidence));
    }

    public static CritiqueFindingDraft advisory(String principleCode, String code, String stepKey,
                                                String message, Map<String, Object> evidence) {
        return new CritiqueFindingDraft(principleCode, code, Severity.ADVISORY, stepKey, message,
                evidence == null ? Map.of() : new LinkedHashMap<>(evidence));
    }
}
