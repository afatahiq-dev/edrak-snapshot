package com.isc.edrak.governance;

import java.util.Set;

/**
 * Which audit actions are reads: the record that something was looked at,
 * not that anything changed.
 *
 * <p>One list, because two consumers depend on it and they disagreed.
 * Retention deletes read audit after its window (ADR-042), and the activity
 * log hides reads unless asked. Until 10 October 2026 each kept its own list.
 * Retention's missed reading a conversation across principals and watching
 * one; both missed {@code TOOL_INVOKED} ({@code get_capability_context}) and
 * {@code RECALL_RATE_LIMITED} (a refused recall). Every action the code writes
 * was checked against this on that day.
 *
 * <p>The SQL and the Java form say the same thing, and
 * {@code AuditActionsAgreeTest} holds them to it. Neither looks at the
 * outcome: a refused read is still a read, and each consumer decides what a
 * refusal means to it.
 */
public final class AuditActions {

    /** Reads whose names no pattern catches. Named, not matched, so a future change cannot slip in. */
    static final Set<String> NAMED_READS = Set.of(
            "SESSION_READ_ACROSS_PRINCIPALS", "TOOL_TRACE_PROVENANCE", "ASSEMBLY_EXPLAINED",
            "TOOL_INVOKED", "RECALL_RATE_LIMITED");

    /** A boolean SQL expression over {@code audit_event.action}; Postgres's default LIKE escape is the backslash. */
    public static final String READ_PREDICATE =
            "(action like '%\\_RECALLED' or action like '%\\_READ' or action like '%\\_WATCHED' "
                    + "or action like 'TOOL\\_GET\\_%' "
                    + "or action in ('SESSION_READ_ACROSS_PRINCIPALS', 'TOOL_TRACE_PROVENANCE', 'ASSEMBLY_EXPLAINED', "
                    + "'TOOL_INVOKED', 'RECALL_RATE_LIMITED'))";

    private AuditActions() {
    }

    public static boolean isRead(String action) {
        return action != null && (action.endsWith("_RECALLED") || action.endsWith("_READ")
                || action.endsWith("_WATCHED") || action.startsWith("TOOL_GET_") || NAMED_READS.contains(action));
    }
}
