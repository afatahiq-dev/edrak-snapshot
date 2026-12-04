package com.isc.edrak.ingestion;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Ingestion limits, the accepted-type allowlist (specification section 8,
 * stage "Validate type/security") and the shape of the queued pipeline.
 *
 * @param maxSize       largest accepted upload
 * @param acceptedTypes media types Edrak will parse; anything else is quarantined
 * @param mode          {@link IngestionMode#ASYNC} queues the pipeline behind a
 *                      202; {@link IngestionMode#SYNC} runs it on the request
 * @param queue         the bounded hand-off between the upload and the actors
 * @param retry         how a failed stage is tried again
 * @param jobTimeout    how long one queue consumer waits for a job before
 *                      moving on to the next; the job's actor carries on
 * @param sweep         the re-queue of jobs the process lost
 */
@ConfigurationProperties(prefix = "edrak.ingestion")
public record IngestionProperties(DataSize maxSize, List<String> acceptedTypes, IngestionMode mode,
                                  Queue queue, Retry retry, Duration jobTimeout, Sweep sweep) {

    private static final DataSize DEFAULT_MAX_SIZE = DataSize.ofMegabytes(25);

    private static final List<String> DEFAULT_TYPES = List.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "text/plain",
            "text/markdown",
            "text/csv",
            "application/json");

    public IngestionProperties {
        maxSize = maxSize == null ? DEFAULT_MAX_SIZE : maxSize;
        acceptedTypes = acceptedTypes == null || acceptedTypes.isEmpty()
                ? DEFAULT_TYPES
                : acceptedTypes.stream().map(type -> type.toLowerCase(Locale.ROOT).trim()).toList();
        mode = mode == null ? IngestionMode.ASYNC : mode;
        queue = queue == null ? new Queue(null, null, null) : queue;
        retry = retry == null ? new Retry(null, null) : retry;
        jobTimeout = jobTimeout == null ? Duration.ofMinutes(30) : jobTimeout;
        sweep = sweep == null ? new Sweep(null, null, null) : sweep;
    }

    /**
     * An allowlist, never a blocklist. An unrecognised type is refused rather
     * than attempted: uploads are untrusted input (section 17), and guessing
     * what to do with an unknown format is how a parser gets handed something
     * it was never meant to read.
     */
    public boolean accepts(String mediaType) {
        if (mediaType == null || mediaType.isBlank()) {
            return false;
        }
        var separator = mediaType.indexOf(';');
        var baseType = (separator < 0 ? mediaType : mediaType.substring(0, separator))
                .trim().toLowerCase(Locale.ROOT);
        return acceptedTypes.contains(baseType);
    }

    public boolean isAsync() {
        return mode == IngestionMode.ASYNC;
    }

    /**
     * @param size       jobs the queue holds before an upload is refused with
     *                   503; sized from the workload model (50 documents a day)
     *                   so a full queue is a burst, not a day's work
     * @param consumers  jobs in flight at once — each holds one consumer thread
     *                   and one actor for its whole run
     * @param retryAfter what a refused upload is told to wait
     */
    public record Queue(Integer size, Integer consumers, Duration retryAfter) {
        public Queue {
            size = size == null ? 100 : size;
            consumers = consumers == null ? 2 : consumers;
            retryAfter = retryAfter == null ? Duration.ofSeconds(30) : retryAfter;
        }
    }

    /**
     * @param maxAttempts tries of one stage, counting the first
     * @param backoff     the wait before each retry, in order; the last entry
     *                    repeats if there are more retries than entries
     */
    public record Retry(Integer maxAttempts, List<Duration> backoff) {
        public Retry {
            maxAttempts = maxAttempts == null ? 4 : Math.max(1, maxAttempts);
            backoff = backoff == null || backoff.isEmpty()
                    ? List.of(Duration.ofSeconds(2), Duration.ofSeconds(8), Duration.ofSeconds(30))
                    : List.copyOf(backoff);
        }

        /** The wait before retry number {@code retry} (1 for the first retry). */
        public Duration backoffFor(int retry) {
            var index = Math.max(0, Math.min(retry - 1, backoff.size() - 1));
            return backoff.get(index);
        }
    }

    /**
     * @param enabled   whether the sweep runs on its timer at all; off in the
     *                  test profile, where contexts share one database and one
     *                  context's sweep would run another's jobs
     * @param period    how often open asynchronous jobs are looked for
     * @param idleAfter how long a job must have gone without progress before it
     *                  is considered lost and re-queued; longer than any single
     *                  stage is expected to take, including its retries
     */
    public record Sweep(Boolean enabled, Duration period, Duration idleAfter) {
        public Sweep {
            enabled = enabled == null || enabled;
            period = period == null ? Duration.ofMinutes(1) : period;
            idleAfter = idleAfter == null ? Duration.ofMinutes(10) : idleAfter;
        }
    }
}
