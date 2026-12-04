package com.isc.edrak.directed;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * PR-B's composer: the agenda step's deterministic directive, unchanged. It is
 * also the fallback every other composer is measured against (BAIP-001 §8.3,
 * §15: "directive model unavailable → deterministic fallback directives per
 * agenda step").
 *
 * <p>Lowest precedence, so a composer PR-C registers takes over without this
 * one being removed.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class DeterministicDirectiveComposer implements DirectiveComposer {

    public static final String NAME = "deterministic";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean deterministic() {
        return true;
    }

    @Override
    public CompletionStage<Directive> compose(DirectiveContext context) {
        return CompletableFuture.completedFuture(context.fallback());
    }
}
