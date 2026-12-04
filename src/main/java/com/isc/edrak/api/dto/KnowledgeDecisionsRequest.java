package com.isc.edrak.api.dto;

import com.isc.edrak.knowledge.KnowledgeBatchDecider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Many decisions under one reason (owner, 18 Oct 2026). Each item is still
 * decided on its own; the reason is recorded on every one of them.
 * {@code acceptUnresolvedEvidence} is the citation gate's second press, exactly
 * as on the single confirm, and means nothing to a rejection.
 */
public record KnowledgeDecisionsRequest(
        @NotNull KnowledgeBatchDecider.Decision decision,
        @NotBlank String reason,
        Boolean acceptUnresolvedEvidence,
        @NotEmpty @Size(max = KnowledgeBatchDecider.MAX_ITEMS) List<@Valid @NotNull DecisionItem> items) {

    /** One version to decide. */
    public record DecisionItem(@NotBlank String ref, @NotNull @Positive Long version) {
    }

    public boolean acceptsUnresolvedEvidence() {
        return Boolean.TRUE.equals(acceptUnresolvedEvidence);
    }

    public List<KnowledgeBatchDecider.Target> toItems() {
        return items.stream().map(item -> new KnowledgeBatchDecider.Target(item.ref(), item.version())).toList();
    }
}
