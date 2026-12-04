package com.isc.edrak.geometry;

import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.EmbeddingProfile;

/**
 * The encoder, watched.
 *
 * <p>A decorator and nothing else. Every method returns exactly what the
 * frozen model returned, the same array by identity, in the same order, with
 * the same failures. BGE-M3 and its bilingual composition are frozen by ADR-043
 * and A1; this class must not be able to change a vector even by accident, so
 * it does not touch one — the copy that goes into the evidence is made later,
 * by {@link GeometryCapture}, after the caller already has the original.
 *
 * <p>Exists only while {@code edrak.geometry.enabled} is true. With the switch
 * off no instance is created and the recall path holds the model itself.
 */
final class RecordingEmbeddingModel implements EmbeddingModel {

    private final EmbeddingModel delegate;
    private final GeometryRecorder recorder;

    RecordingEmbeddingModel(EmbeddingModel delegate, GeometryRecorder recorder) {
        this.delegate = delegate;
        this.recorder = recorder;
    }

    EmbeddingModel delegate() {
        return delegate;
    }

    @Override
    public EmbeddingProfile profile() {
        return delegate.profile();
    }

    @Override
    public float[] embedDocument(String text) {
        var vector = delegate.embedDocument(text);
        recorder.noteEmbedding(delegate.profile(), GeometryCapture.Purpose.DOCUMENT, text, vector);
        return vector;
    }

    @Override
    public float[] embedQuery(String text) {
        var vector = delegate.embedQuery(text);
        recorder.noteEmbedding(delegate.profile(), GeometryCapture.Purpose.QUERY, text, vector);
        return vector;
    }
}
