package com.isc.edrak.helixfeedback;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The owner's side of the feedback queue: read it, export it, and stop what should not go. Reading is for
 * validators (the queue says what EdrakQi would send outside, which is the owner's decision); holding, releasing and
 * discarding are a person's acts, never an agent's. Every read and act is audited.
 */
@Service
public class HelixFeedbackService {

    public static final String ACTION_READ = "HELIX_FEEDBACK_READ";
    public static final String ACTION_EXPORT_READ = "HELIX_FEEDBACK_EXPORT_READ";
    public static final String ACTION_HELD = "HELIX_FEEDBACK_HELD";
    public static final String ACTION_RELEASED = "HELIX_FEEDBACK_RELEASED";
    public static final String ACTION_DISCARDED = "HELIX_FEEDBACK_DISCARDED";

    static final int DEFAULT_LIMIT = 100;
    static final int MAX_LIMIT = 1000;

    /** Where the queue stands and what it is allowed to do. */
    public record Status(boolean queueEnabled, boolean sendEnabled, Classification ceiling, int maxPerHour,
                         boolean ingestAvailable, String ingest, Map<FeedbackState, Integer> counts) {
    }

    private final HelixFeedbackStore store;
    private final HelixFeedbackProperties properties;
    private final HelixIngest ingest;
    private final AuditService audit;
    private final Clock clock;

    public HelixFeedbackService(HelixFeedbackStore store, HelixFeedbackProperties properties, HelixIngest ingest,
                                AuditService audit, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.ingest = ingest;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Status status(CallerIdentity caller) {
        requireValidator(caller, ACTION_READ);
        return new Status(properties.queueEnabled(), properties.sendEnabled(), properties.ceiling(),
                properties.maxPerHour(), ingest.available(), ingest.name(), store.countByState());
    }

    @Transactional(readOnly = true)
    public List<HelixFeedbackStore.Row> list(FeedbackState state, FeedbackKind kind, Integer limit,
                                             CallerIdentity caller) {
        requireValidator(caller, ACTION_READ);
        var rows = store.list(state, kind, bounded(limit));
        audit.recordRead(caller, ACTION_READ, HelixFeedbackQueue.OBJECT, null, null, null,
                filter(state, kind, rows.size()));
        return rows;
    }

    @Transactional(readOnly = true)
    public HelixFeedbackStore.Row require(String ref, CallerIdentity caller) {
        requireValidator(caller, ACTION_READ);
        var row = store.find(normalised(ref)).orElseThrow(() -> new HelixFeedbackNotFoundException(ref));
        audit.recordRead(caller, ACTION_READ, HelixFeedbackQueue.OBJECT, row.id(), row.publicId(), row.subjectVersion(),
                Map.of());
        return row;
    }

    /** The items, oldest first, for the owner to read or hand over as JSON lines. Default: what is QUEUED. */
    @Transactional(readOnly = true)
    public List<HelixFeedbackStore.Row> export(FeedbackState state, CallerIdentity caller) {
        requireValidator(caller, ACTION_EXPORT_READ);
        var rows = new java.util.ArrayList<>(store.list(state == null ? FeedbackState.QUEUED : state, null, MAX_LIMIT));
        java.util.Collections.reverse(rows);
        audit.recordRead(caller, ACTION_EXPORT_READ, HelixFeedbackQueue.OBJECT, null, null, null,
                filter(state == null ? FeedbackState.QUEUED : state, null, rows.size()));
        return rows;
    }

    /** QUEUED → HELD: not sent until the person releases it. */
    @Transactional
    public HelixFeedbackStore.Row hold(String ref, String reason, CallerIdentity caller) {
        var row = lockForAct(ref, caller, ACTION_HELD);
        if (row.state() != FeedbackState.QUEUED) {
            throw new IllegalStateException(row.publicId() + " is " + row.state() + "; only a QUEUED item is held.");
        }
        return act(row, FeedbackState.HELD, blankToNull(reason), caller, ACTION_HELD);
    }

    /** HELD → QUEUED: it may be sent again, when sending is allowed. */
    @Transactional
    public HelixFeedbackStore.Row release(String ref, CallerIdentity caller) {
        var row = lockForAct(ref, caller, ACTION_RELEASED);
        if (row.state() != FeedbackState.HELD) {
            throw new IllegalStateException(row.publicId() + " is " + row.state() + "; only a HELD item is released.");
        }
        if ((row.kind() == FeedbackKind.SUGGESTION_OUTCOME || row.kind() == FeedbackKind.HELIX_PROPOSALS_DECIDED)
                && store.list(FeedbackState.QUEUED, row.kind(), MAX_LIMIT).stream()
                .anyMatch(r -> r.subjectRef().equals(row.subjectRef()))) {
            throw new IllegalStateException("Newer counts for " + row.subjectRef() + " are already queued; "
                    + "discard " + row.publicId() + " instead.");
        }
        return act(row, FeedbackState.QUEUED, null, caller, ACTION_RELEASED);
    }

    /** QUEUED or HELD → DISCARDED, with a reason: it is never sent. */
    @Transactional
    public HelixFeedbackStore.Row discard(String ref, String reason, CallerIdentity caller) {
        var row = lockForAct(ref, caller, ACTION_DISCARDED);
        if (row.state() != FeedbackState.QUEUED && row.state() != FeedbackState.HELD) {
            throw new IllegalStateException(row.publicId() + " is " + row.state()
                    + "; only a QUEUED or HELD item is discarded.");
        }
        if (blankToNull(reason) == null) {
            throw new IllegalArgumentException("Say why " + row.publicId() + " should never be sent; the reason is "
                    + "kept on the record.");
        }
        return act(row, FeedbackState.DISCARDED, reason.strip(), caller, ACTION_DISCARDED);
    }

    private HelixFeedbackStore.Row lockForAct(String ref, CallerIdentity caller, String action) {
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, action, HelixFeedbackQueue.OBJECT, null, ref, null, Map.of("reason",
                    caller.actorType() != ActorType.HUMAN ? "not a person" : "no validate scope"));
            throw new NotAuthorizedException("What EdrakQi would tell Helix is held, released or discarded by a "
                    + "person with validate authority; an agent never does.");
        }
        return store.lock(normalised(ref)).orElseThrow(() -> new HelixFeedbackNotFoundException(ref));
    }

    private HelixFeedbackStore.Row act(HelixFeedbackStore.Row row, FeedbackState to, String reason,
                                       CallerIdentity caller, String action) {
        store.decide(row.id(), to, caller.subject(), reason, clock.instant());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("from", row.state().name());
        detail.put("to", to.name());
        if (reason != null) {
            detail.put("reason", reason);
        }
        audit.recordAllowed(caller, action, HelixFeedbackQueue.OBJECT, row.id(), row.publicId(), row.subjectVersion(),
                detail);
        return store.find(row.publicId()).orElseThrow();
    }

    private void requireValidator(CallerIdentity caller, String action) {
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, action, HelixFeedbackQueue.OBJECT, null, null, null,
                    Map.of("reason", "no validate scope"));
            throw new NotAuthorizedException("What EdrakQi would tell Helix is read by validators: it is the owner's "
                    + "decision whether it leaves.");
        }
    }

    private static Map<String, Object> filter(FeedbackState state, FeedbackKind kind, int returned) {
        var out = new LinkedHashMap<String, Object>();
        if (state != null) {
            out.put("state", state.name());
        }
        if (kind != null) {
            out.put("kind", kind.name());
        }
        out.put("returned", returned);
        return out;
    }

    private static int bounded(Integer limit) {
        return limit == null || limit < 1 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
    }

    private static String normalised(String ref) {
        return ref == null ? "" : ref.strip().toUpperCase(java.util.Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
