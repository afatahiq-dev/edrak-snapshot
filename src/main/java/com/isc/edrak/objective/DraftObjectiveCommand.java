package com.isc.edrak.objective;

import com.isc.edrak.common.Classification;

import java.util.List;
import java.util.Map;

/**
 * A drafted Interaction Objective, or a new version of one (BAIP-001 §6.2).
 *
 * <p>The budget defaults are §6.2's example: 45 minutes, 80 turns, six
 * directives a minute. They are filled in when a draft leaves them out, and
 * the person approving sees them like every other field.
 */
public record DraftObjectiveCommand(
        ObjectiveMovement movement,
        ObjectiveKind kind,
        String statement,
        String domain,
        List<String> inScope,
        List<String> outOfScope,
        Classification classificationCeiling,
        List<String> focusComponents,
        String expertFunction,
        String expertExpertise,
        String expertLanguage,
        List<Map<String, Object>> exitCriteria,
        Integer budgetMaxMinutes,
        Integer budgetMaxTurns,
        Integer budgetMaxDirectivesPerMinute,
        String carriesForward) {

    public static final int DEFAULT_MAX_MINUTES = 45;
    public static final int DEFAULT_MAX_TURNS = 80;
    public static final int DEFAULT_MAX_DIRECTIVES_PER_MINUTE = 6;

    public DraftObjectiveCommand {
        statement = statement == null ? null : statement.trim();
        domain = domain == null ? null : domain.trim();
        inScope = clean(inScope);
        outOfScope = clean(outOfScope);
        focusComponents = clean(focusComponents);
        expertFunction = expertFunction == null || expertFunction.isBlank() ? null : expertFunction.trim().toUpperCase();
        expertExpertise = expertExpertise == null || expertExpertise.isBlank() ? null : expertExpertise.trim();
        expertLanguage = expertLanguage == null || expertLanguage.isBlank() ? null : expertLanguage.trim();
        exitCriteria = exitCriteria == null ? List.of() : List.copyOf(exitCriteria);
        budgetMaxMinutes = budgetMaxMinutes == null ? DEFAULT_MAX_MINUTES : budgetMaxMinutes;
        budgetMaxTurns = budgetMaxTurns == null ? DEFAULT_MAX_TURNS : budgetMaxTurns;
        budgetMaxDirectivesPerMinute = budgetMaxDirectivesPerMinute == null
                ? DEFAULT_MAX_DIRECTIVES_PER_MINUTE : budgetMaxDirectivesPerMinute;
        carriesForward = carriesForward == null || carriesForward.isBlank() ? null : carriesForward.trim();
    }

    private static List<String> clean(List<String> values) {
        return values == null ? List.of()
                : values.stream().filter(v -> v != null && !v.isBlank()).map(String::trim).distinct().toList();
    }
}
