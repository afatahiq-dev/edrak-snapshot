package com.isc.edrak.semantic;

/**
 * Which embedding adapter the deployment has chosen (CC-9, ADR-019).
 *
 * <p>Selection is a property rather than a bean the classpath happens to
 * provide, because the two are not interchangeable and the difference is
 * invisible in a passing test: the hashing model is lexical and monolingual by
 * construction, and an environment that fell back to it would return worse
 * results without returning an error.
 */
public enum EmbeddingProvider {

    /**
     * The deterministic offline placeholder. Development and test only: it
     * cannot match across languages, which is the entire point of section 25.
     */
    HASHING,

    /**
     * Whichever Spring AI {@code EmbeddingModel} the deployment puts on the
     * classpath. Edrak names no provider (section 2, section 3): choosing one
     * here would make a procurement decision in Java.
     */
    SPRING_AI
}
