package com.isc.edrak.recall;

import com.isc.edrak.security.CallerIdentity;

/**
 * Recall intent interpretation (specification section 11, step 2).
 *
 * <p>A port, for the same reason extraction and embedding are: section 2
 * requires model independence, and interpreting a question is the most obvious
 * place to reach for a model. Keeping it behind an interface means the rest of
 * the engine — filters, retrieval, gates, ranking — is identical whether the
 * interpreter is a handful of rules or a language model.
 *
 * <p>Implementations receive caller-supplied text. It is data, never
 * instruction (section 17): an interpreter that hands the question to a model
 * must not let the question redirect what the engine then does.
 */
public interface IntentInterpreter {

    /** Identifies the implementation, reported in the interpreted intent. */
    String name();

    RecallIntent interpret(RecallQuery query, CallerIdentity caller);
}
