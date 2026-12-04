package com.isc.edrak.ingestion;

/**
 * How an upload is processed.
 *
 * <p>{@code SYNC} runs every stage on the request thread inside one
 * transaction and answers with the finished job — the original pipeline, kept
 * for the test suite and for the C1 evaluation runner, whose candidate
 * isolation depends on a job finishing before the run that started it moves
 * on. {@code ASYNC} makes the upload durable, answers 202 and hands the job to
 * the queued pipeline. The mode is recorded on the job so an operator reading
 * a record knows which path produced it.
 */
public enum IngestionMode {
    SYNC, ASYNC
}
