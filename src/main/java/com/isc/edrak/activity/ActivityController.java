package com.isc.edrak.activity;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * Everything that happened, by everyone: the audit record as a log.
 *
 * <p>The owner asked on 10 October 2026 to "check everything happening under
 * the hood … not just my account". The record held 13,638 rows and no page or
 * API showed them; each surface showed its own slice, and only to the person
 * it was about.
 *
 * <p>Read by a person, never an agent, who holds {@code edrak.validate} and
 * RESTRICTED clearance. The log names every principal and every object,
 * restricted ones included, so anything less would let this page answer
 * questions the object pages would refuse. Refused in the service as well as
 * at the chain, as the wire is: the chain is configuration and this is the
 * rule.
 *
 * <p>Reading is itself recorded, as {@code ACTIVITY_READ}: once per page or
 * facet read, once per watch opened, never per row a watch pushes. The name
 * ends in {@code _READ} so retention treats it as read audit.
 *
 * <p>There is no write verb here and there will not be one. A log that can be
 * edited is not evidence.
 */
@RestController
@RequestMapping("/api/v1/activity")
public class ActivityController {

    public static final String ACTION_READ = "ACTIVITY_READ";
    public static final String OBJECT_TYPE = "AUDIT_EVENT";

    /** Half an hour, as the other streams use; the browser reconnects with the last row it saw. */
    private static final long WATCH_TIMEOUT_MS = 30L * 60L * 1000L;

    private final ActivityLog activity;
    private final ActivityWatch watch;
    private final AuditService audit;
    private final CallerIdentityResolver callerResolver;

    public ActivityController(ActivityLog activity, ActivityWatch watch, AuditService audit,
                              CallerIdentityResolver callerResolver) {
        this.activity = activity;
        this.watch = watch;
        this.audit = audit;
        this.callerResolver = callerResolver;
    }

    /**
     * One page of the log, newest first.
     *
     * @param action a prefix: {@code SESSION_} finds every act on a conversation
     * @param object a public id ({@code KN-00000012}) or an object's UUID
     * @param before the {@code next} of the previous page
     * @param kind   {@code acts}: only what changed something or was refused; {@code all} or absent: reads too
     */
    @GetMapping
    public ActivityPage page(@RequestParam(required = false) String actor,
                             @RequestParam(required = false) String actorType,
                             @RequestParam(required = false) String agentId,
                             @RequestParam(required = false) String action,
                             @RequestParam(required = false) String objectType,
                             @RequestParam(required = false) String object,
                             @RequestParam(required = false) String outcome,
                             @RequestParam(required = false) String from,
                             @RequestParam(required = false) String to,
                             @RequestParam(required = false) String before,
                             @RequestParam(required = false) Integer limit,
                             @RequestParam(required = false) String exclude,
                             @RequestParam(required = false) String kind) {
        var caller = reader("reading the activity log");
        var filter = ActivityLog.Filter.of(actor, actorType, agentId, action, objectType, object, outcome, from, to, exclude, kind);
        var cursor = ActivityLog.Cursor.parse(before);
        var size = ActivityLog.limit(limit);
        var detail = new java.util.LinkedHashMap<String, Object>(filter.asDetail());
        detail.put("surface", "list");
        if (cursor != null) {
            detail.put("before", cursor.toString());
        }
        detail.put("limit", size);
        // Before the read is served: a read that cannot be recorded is not served.
        audit.recordRead(caller, ACTION_READ, OBJECT_TYPE, null, null, null, detail);
        var rows = activity.page(filter, cursor, size + 1);
        var more = rows.size() > size;
        var shown = more ? rows.subList(0, size) : rows;
        return new ActivityPage(List.copyOf(shown),
                more && !shown.isEmpty() ? shown.getLast().cursor() : null);
    }

    /** What the log can be narrowed by, and how many rows each choice holds. */
    @GetMapping("/facets")
    public ActivityFacets facets() {
        var caller = reader("reading what the activity log can be narrowed by");
        audit.recordRead(caller, ACTION_READ, OBJECT_TYPE, null, null, null, Map.of("surface", "facets"));
        return activity.facets();
    }

    /**
     * The log from here on, as it is written: {@code activity} events whose
     * data is one row and whose id is that row's cursor.
     *
     * @param after where the reader's list ends; a reconnecting browser sends
     *              {@code Last-Event-ID} instead, which wins
     */
    @GetMapping(value = "/watch", produces = "text/event-stream")
    public SseEmitter watch(@RequestParam(required = false) String after,
                            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
                            @RequestParam(required = false) String actor,
                            @RequestParam(required = false) String actorType,
                            @RequestParam(required = false) String agentId,
                            @RequestParam(required = false) String action,
                            @RequestParam(required = false) String objectType,
                            @RequestParam(required = false) String object,
                            @RequestParam(required = false) String outcome,
                            @RequestParam(required = false) String exclude,
                            @RequestParam(required = false) String kind) {
        var caller = reader("following the activity log");
        var filter = ActivityLog.Filter.of(actor, actorType, agentId, action, objectType, object, outcome, null, null, exclude, kind);
        var cursor = ActivityLog.Cursor.parse(lastEventId != null && !lastEventId.isBlank() ? lastEventId : after);
        var detail = new java.util.LinkedHashMap<String, Object>(filter.asDetail());
        detail.put("surface", "watch");
        if (cursor != null) {
            detail.put("after", cursor.toString());
        }
        audit.recordRead(caller, ACTION_READ, OBJECT_TYPE, null, null, null, detail);
        return watch.open(new SseEmitter(WATCH_TIMEOUT_MS), filter, cursor);
    }

    /**
     * A person with the validator's scope and RESTRICTED clearance, or nobody.
     * A refusal is recorded too: who tried to read the log is part of the log.
     */
    private CallerIdentity reader(String purpose) {
        var caller = callerResolver.current();
        String why = null;
        if (caller.isAgent()) {
            why = "The activity log is read by a person. It names every principal and every act, and an agent "
                    + "reads its own conversation through its own credential.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            why = "Reading the activity log is a validator's reading: it shows every person's and agent's acts.";
        } else if (!caller.mayRead(Classification.RESTRICTED)) {
            why = "Reading the activity log needs RESTRICTED clearance: it names restricted objects and the "
                    + "people who acted on them.";
        }
        if (why != null) {
            audit.recordDenied(caller, ACTION_READ, OBJECT_TYPE, null, null, null, Map.of("purpose", purpose));
            throw new NotAuthorizedException(why);
        }
        return caller;
    }

    /** @param next the cursor for the following (older) page, or null when this is the oldest */
    public record ActivityPage(List<ActivityRow> rows, String next) {
    }
}
