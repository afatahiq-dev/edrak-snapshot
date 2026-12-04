package com.isc.edrak.enrichment;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.helixfeedback.HelixFeedbackProperties;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Helix on the Connectors page (owner, 30 October 2026: "Add the Helix card"). Helix is not an MCP in the
 * directory — EdrakQi reaches it over its advisor API — so the owner looked for it there and did not find it. This
 * is what the card shows, read-only: where Helix is, which product, a hint of the key, whether it is configured and
 * what it is allowed to do, how it has been answering, and a test of the connection that spends nothing.
 *
 * <p>The key. Only {@link HelixProperties#keyHint()} leaves here: its first three characters and its length. The key
 * itself is in {@link HelixProperties} and nowhere else — not in this view, not in the audit, not in a failure. The
 * key and the product are changed in the server's environment file, never from the console.
 *
 * <p>The activity. Read from the wire (ADR-073), the cheapest honest record: every exchange with Helix — asks,
 * background asks and feedback alike — is one {@code mcp_exchange} row on channel HTTP under endpoint
 * {@value HelixAdvisorClient#WIRE_ENDPOINT}, with the status Helix gave and, for one that failed, Helix's reason
 * as {@link HelixAdvisorClient} named it, on an index by channel and time. {@code enrichment_request} would miss
 * feedback and count a ceiling refusal that never left EdrakQi as Helix's failure; {@code helix_feedback} has no
 * failures at all. The wire's limit is said rather than hidden: with the wire switched off nothing is heard, and the
 * view says so ({@link Activity#heard()}). Connection tests are on the wire too, and left out of the activity.
 *
 * <p>Who. Reading it is a validator's, as the Connectors page and what EdrakQi would tell Helix are; testing it is
 * a person's act under validate, as testing an MCP in the directory is, and audited with its outcome.
 */
@Service
public class HelixConnection {

    public static final String ACTION_READ = "HELIX_CONNECTION_READ";
    public static final String ACTION_TEST = "HELIX_CONNECTION_TEST";
    static final String OBJECT = "HELIX_CONNECTION";
    /** The window the counts are over. */
    static final Duration DAY = Duration.ofHours(24);

    private final HelixProperties helix;
    private final HelixThreadProperties threads;
    private final HelixFeedbackProperties feedback;
    private final EnrichmentService enrichment;
    private final HelixConnectionProbe probe;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean wireEnabled;

    public HelixConnection(HelixProperties helix, HelixThreadProperties threads, HelixFeedbackProperties feedback,
                           EnrichmentService enrichment, HelixConnectionProbe probe, JdbcTemplate jdbc,
                           AuditService audit, PlatformTransactionManager transactions, Clock clock,
                           @Value("${edrak.wire.enabled:true}") boolean wireEnabled) {
        this.helix = helix;
        this.threads = threads;
        this.feedback = feedback;
        this.enrichment = enrichment;
        this.probe = probe;
        this.jdbc = jdbc;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
        this.wireEnabled = wireEnabled;
    }

    /**
     * The card.
     *
     * @param configured    whether the product id and the key are both set
     * @param reason        what is missing, by variable name, when not configured; the status's own words
     * @param baseUrl       Helix's API root
     * @param productId     the product EdrakQi's threads are opened under; null when unset
     * @param key           at most the key's first three characters and its length; null when unset
     * @param feedbackSend  whether what EdrakQi would tell Helix is sent ({@code EDRAK_HELIX_FEEDBACK_SEND_ENABLED})
     * @param feedbackPerHour items sent at most per rolling hour
     * @param threadsStateful whether one thread is kept per experience or pain ({@code EDRAK_HELIX_THREADS_STATEFUL})
     * @param status        the enrichment status: automatic asking and its per-hour caps, the queue
     * @param activity      how Helix has been answering
     */
    public record View(boolean configured, String reason, String baseUrl, String productId,
                       HelixProperties.KeyHint key, boolean feedbackSend, int feedbackPerHour, boolean threadsStateful,
                       EnrichmentService.Status status, Activity activity) {
    }

    /**
     * Helix's recent answers, from the wire.
     *
     * @param heard        whether the wire records Helix's exchanges at all; false: nothing below can be known
     * @param lastAnswered the last exchange Helix answered; null when none is recorded
     * @param lastFailed   the last one that ended without an answer; null when none is recorded
     * @param answered     answered in the last 24 hours
     * @param failed       ended without an answer in the last 24 hours
     */
    public record Activity(boolean heard, Exchange lastAnswered, Exchange lastFailed, int answered, int failed) {
    }

    /**
     * One exchange with Helix.
     *
     * @param at     when it was heard
     * @param kind   what was asked for: the enrichment kind (SIMILAR_EXPERIENCES, PAIN_WEIGHT …), FEEDBACK, or ask
     * @param ref    the ENR- request or HFB- item it was for, when it names one
     * @param status Helix's HTTP status; null when it never answered
     * @param reason why it ended without an answer, as Helix's refusal was named; null for an answer
     */
    public record Exchange(Instant at, String kind, String ref, Integer status, String reason) {
    }

    /** The test's result, as the card shows it, with when it ran. */
    public record Test(HelixConnectionProbe.Outcome outcome, boolean reachable, Integer status, String statusText,
                       String productId, Boolean productFound, String productName, int listed,
                       boolean moreThanListed, long tookMs, Instant at) {
    }

    public View view(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, ACTION_READ, OBJECT, null, null, null, Map.of("reason", "no validate scope"));
            throw new NotAuthorizedException("Helix's connection is read by validators, as the Connectors page is.");
        }
        return new View(helix.configured(), helix.missing(), helix.baseUrl(), helix.productId(), helix.keyHint(),
                feedback.sendEnabled(), feedback.maxPerHour(), threads.stateful(), enrichment.status(), activity());
    }

    /**
     * Tests the connection: one GET of the organization's products, never a run (see
     * {@link HelixConnectionProbe}). A person's act under validate; audited with who, the outcome, the status and
     * how long it took — never the key.
     */
    public Test test(CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, ACTION_TEST, OBJECT, null, null, null, Map.of("reason",
                    caller.actorType() != ActorType.HUMAN ? "not a person" : "no validate scope"));
            throw new NotAuthorizedException("Testing Helix's connection is a person's act under the "
                    + CallerIdentity.SCOPE_VALIDATE + " scope, as testing an MCP is.");
        }
        var r = probe.test(caller);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("outcome", r.outcome().name());
        if (r.status() != null) {
            detail.put("status", r.status());
        }
        detail.put("statusText", r.statusText());
        if (r.productFound() != null) {
            detail.put("productFound", r.productFound());
        }
        detail.put("tookMs", r.tookMs());
        if (r.outcome() == HelixConnectionProbe.Outcome.REACHED) {
            tx.executeWithoutResult(s -> audit.recordAllowed(caller, ACTION_TEST, OBJECT, null, null, null, detail));
        } else {
            audit.recordFailed(caller, ACTION_TEST, OBJECT, null, null, null, detail);
        }
        return new Test(r.outcome(), r.reachable(), r.status(), r.statusText(), helix.productId(), r.productFound(),
                r.productName(), r.listed(), r.moreThanListed(), r.tookMs(), clock.instant());
    }

    private static final String HELIX_ROWS = """
            FROM mcp_exchange
            WHERE channel = 'HTTP' AND endpoint_name = ? AND tool_name <> ?
            """;

    private Activity activity() {
        if (!wireEnabled) {
            return new Activity(false, null, null, 0, 0);
        }
        var since = Timestamp.from(clock.instant().minus(DAY));
        var counts = jdbc.queryForMap("SELECT count(*) FILTER (WHERE outcome = 'ANSWERED') AS answered, "
                        + "count(*) FILTER (WHERE outcome <> 'ANSWERED') AS failed " + HELIX_ROWS
                        + "AND occurred_at >= ?",
                HelixAdvisorClient.WIRE_ENDPOINT, HelixConnectionProbe.WIRE_NAME, since);
        return new Activity(true, last("= 'ANSWERED'"), last("<> 'ANSWERED'"),
                ((Number) counts.get("answered")).intValue(), ((Number) counts.get("failed")).intValue());
    }

    private Exchange last(String outcome) {
        var rows = jdbc.query("SELECT occurred_at, tool_name, status_code, error_text, "
                        + "coalesce(request_body ->> 'enrichment', request_body ->> 'feedback') AS ref "
                        + HELIX_ROWS + "AND outcome " + outcome + " ORDER BY occurred_at DESC LIMIT 1",
                HelixConnection::exchange, HelixAdvisorClient.WIRE_ENDPOINT, HelixConnectionProbe.WIRE_NAME);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static Exchange exchange(ResultSet rs, int row) throws SQLException {
        var status = rs.getObject("status_code", Integer.class);
        return new Exchange(rs.getTimestamp("occurred_at").toInstant(), rs.getString("tool_name"),
                rs.getString("ref"), status, rs.getString("error_text"));
    }
}
