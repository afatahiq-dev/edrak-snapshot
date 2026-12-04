package com.isc.edrak.semantic;

import java.util.Map;
import java.util.UUID;

/**
 * One vector plus its payload.
 *
 * <p>The point id is a canonical id, not a synthetic one. For institutional
 * memory it is the object's id: a knowledge entry or an experience has exactly
 * one confirmed version in the index, so re-projecting it replaces its point
 * rather than accumulating one per version. For working memory (ADR-033) it is
 * the proposed <em>version's</em> id, because an experience may hold a
 * confirmed version and a later proposal at once and each is its own point;
 * the payload's {@code canonical_object_id} still names the experience.
 */
public record SemanticPoint(UUID pointId, float[] vector, Map<String, Object> payload) {
}
