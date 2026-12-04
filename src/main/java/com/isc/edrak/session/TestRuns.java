package com.isc.edrak.session;

import java.util.Locale;

/**
 * What makes a conversation an integration test (ADR-082), in one place: the
 * session says so when it opens, or a validator says so later. A test run is
 * never a source, never demand, never on What needs you and never a reason to
 * ask Helix; on a deployment with a production profile it is refused at open.
 *
 * <p>Said at open: the purpose or the business objective begins
 * "[integration test]" or "Integration test", or the objective carries
 * "[integration test]" anywhere. Nawaar's automated runs say so; Labeeb's
 * harness says nothing, so it is treated as a real customer.
 *
 * <p>Said later: {@code agent_session.test_run_at} (V126), set at open for a
 * session that said so, and by a validator's act for one that did not
 * ({@code TestRunWithdrawal}). The stored mark is what every reader counts by.
 */
public final class TestRuns {

    private TestRuns() {
    }

    /** True when the session said, at open, that it is an integration test. */
    public static boolean stated(String purpose, String objective) {
        for (var text : new String[]{purpose, objective}) {
            var t = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
            if (t.startsWith("[integration test]") || t.startsWith("integration test")) {
                return true;
            }
        }
        return objective != null && objective.toLowerCase(Locale.ROOT).contains("[integration test]");
    }

    public static boolean stated(AgentSession session) {
        return stated(session.getPurpose(), objectiveOf(session));
    }

    static String objectiveOf(AgentSession session) {
        return session.getContext() != null && session.getContext().get("business_objective") instanceof String s
                ? s : null;
    }
}
