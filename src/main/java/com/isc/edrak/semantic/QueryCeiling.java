package com.isc.edrak.semantic;

import com.isc.edrak.common.Classification;
import com.isc.edrak.directed.Phrases;

import java.util.List;

/**
 * Mining checklist C-10: a question is held to the projection ceiling before it is embedded.
 *
 * <p>Stored records are checked by their classification before they are projected ({@link ProjectionCeiling}). A
 * question has none: it is a caller's words, a person's turn matched against the experiences ISC holds, or a session's
 * focus, and until now every one of them reached a managed provider whatever it said. Such words are judged by the one
 * rule every other outbound path uses for a person's words ({@link Phrases#classificationOf}): CONFIDENTIAL when they
 * carry a confidentiality marker, else INTERNAL. A question above the ceiling is not sent; {@link #embedQuery} throws
 * {@link EmbeddingWithheldException}, and the caller searches without the semantic leg (lexically), which is what it
 * already does when the provider is down, without counting the refusal as an outage.
 *
 * <p>Wrapped around the whole adapter, the query cache included, so a withheld question is never cached either. Stored
 * text ({@link #embedDocument}) passes: its callers check the record's own classification first.
 */
public final class QueryCeiling implements EmbeddingModel {

    private final EmbeddingModel delegate;
    private final ProjectionCeiling ceiling;

    public QueryCeiling(EmbeddingModel delegate, ProjectionCeiling ceiling) {
        this.delegate = delegate;
        this.ceiling = ceiling == null ? new ProjectionCeiling(null) : ceiling;
    }

    /** Whether these words may be embedded as a question under this provider. */
    public static boolean admits(ProjectionCeiling ceiling, EmbeddingProfile profile, String words) {
        return ceiling.admits(profile, Phrases.classificationOf(words));
    }

    /** The model behind the ceiling: the query cache, or the adapter itself when the cache is switched off. */
    public EmbeddingModel delegate() {
        return delegate;
    }

    @Override
    public EmbeddingProfile profile() {
        return delegate.profile();
    }

    @Override
    public float[] embedDocument(String text) {
        return delegate.embedDocument(text);
    }

    @Override
    public List<float[]> embedDocuments(List<String> texts) {
        return delegate.embedDocuments(texts);
    }

    @Override
    public float[] embedQuery(String text) {
        if (!admits(ceiling, delegate.profile(), text)) {
            throw new EmbeddingWithheldException("The question carries a confidentiality marker and the embedding "
                    + "provider runs outside ISC (ceiling " + ceiling.under(delegate.profile()) + "): not sent.");
        }
        return delegate.embedQuery(text);
    }
}
