package com.isc.edrak.governance.evidence;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads what each decision on an object had in front of it (ADR-095 §2).
 *
 * <p>Read as the activity log is read: by a person holding {@code edrak.validate} and RESTRICTED clearance, never an
 * agent. A record names the decider, their reason and what Helix said of the object, across every classification, so
 * anything less would let this answer what the object's own pages refuse. The read is itself recorded.
 */
@Service
public class DecisionEvidenceReader {

    public static final String ACTION_READ = "DECISION_EVIDENCE_READ";
    public static final String OBJECT_TYPE = "DECISION_EVIDENCE";

    /** One decision as recorded. Evidence items are references: {@code kind}, {@code ref}, and what qualifies them. */
    public record Entry(String objectType, String objectPublicId, Long objectVersion, String action, String decidedBy,
                        String actorType, String underRuleRef, String reasoning,
                        List<Map<String, Object>> supportingEvidence, List<Map<String, Object>> contradictingEvidence,
                        String confidence, String confidenceSource, Boolean contradictionsAnswered, Instant decidedAt,
                        Instant recordedAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AuditService audit;

    public DecisionEvidenceReader(JdbcTemplate jdbc, ObjectMapper json, AuditService audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
    }

    /** Every recorded decision on {@code objectRef}, or on one version of it, oldest first. */
    public List<Entry> of(String objectRef, Long version, CallerIdentity caller) {
        if (objectRef == null || objectRef.isBlank()) {
            throw new IllegalArgumentException("Name the object: ?object=PAIN-00000012, KN-00000012, EXP-….");
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("object", objectRef);
        if (version != null) {
            detail.put("version", version);
        }
        require(caller, detail);
        audit.recordRead(caller, ACTION_READ, OBJECT_TYPE, null, objectRef, version, detail);
        return version == null
                ? jdbc.query("select * from decision_evidence where object_public_id = ? order by decided_at, id",
                        this::entry, objectRef)
                : jdbc.query("select * from decision_evidence where object_public_id = ? and object_version = ? "
                        + "order by decided_at, id", this::entry, objectRef, version);
    }

    private void require(CallerIdentity caller, Map<String, Object> detail) {
        String why = null;
        if (caller.isAgent()) {
            why = "A decision's evidence is read by a person: it names who decided and why, across every classification.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            why = "Reading a decision's evidence is a validator's reading, as the activity log is.";
        } else if (!caller.mayRead(Classification.RESTRICTED)) {
            why = "Reading a decision's evidence needs RESTRICTED clearance, as the activity log does.";
        }
        if (why != null) {
            audit.recordDenied(caller, ACTION_READ, OBJECT_TYPE, null, null, null, detail);
            throw new NotAuthorizedException(why);
        }
    }

    @SuppressWarnings("unchecked")
    private Entry entry(ResultSet rs, int n) throws SQLException {
        return new Entry(rs.getString("object_type"), rs.getString("object_public_id"),
                (Long) rs.getObject("object_version"), rs.getString("action"), rs.getString("decided_by"),
                rs.getString("actor_type"), rs.getString("under_rule_ref"), rs.getString("reasoning"),
                (List<Map<String, Object>>) json.readValue(rs.getString("supporting_evidence"), List.class),
                (List<Map<String, Object>>) json.readValue(rs.getString("contradicting_evidence"), List.class),
                rs.getString("confidence"), rs.getString("confidence_source"),
                (Boolean) rs.getObject("contradictions_answered"), rs.getTimestamp("decided_at").toInstant(),
                rs.getTimestamp("recorded_at").toInstant());
    }
}
