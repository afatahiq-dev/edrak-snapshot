package com.isc.edrak.session.semantic;

import java.util.List;

/**
 * What the evaluator is shown for one synced human turn: the turn, the turns
 * before it, the session's domain package reduced to ids, titles and
 * standing, and the objects the session has touched. All of it is data —
 * the injection rule of C1 measure 9 applies to conversation exactly as it
 * applies to documents.
 */
public record SemanticContext(
        String sessionPublicId,
        String turnId,
        String turnText,
        List<PriorTurn> priorTurns,
        List<GovernedObject> packageObjects,
        List<String> touchedObjectIds) {

    public record PriorTurn(String turnId, String role, String text) {
    }

    /** A governed object as the package presents it: id, title, lifecycle state, standing if known. */
    public record GovernedObject(String publicId, String title, String state, String standing) {
    }

    public SemanticContext {
        priorTurns = priorTurns == null ? List.of() : List.copyOf(priorTurns);
        packageObjects = packageObjects == null ? List.of() : List.copyOf(packageObjects);
        touchedObjectIds = touchedObjectIds == null ? List.of() : List.copyOf(touchedObjectIds);
    }

    public boolean knows(String publicId) {
        return touchedObjectIds.contains(publicId)
                || packageObjects.stream().anyMatch(o -> o.publicId().equals(publicId));
    }
}
