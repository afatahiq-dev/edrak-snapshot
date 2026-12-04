package com.isc.edrak.governance;

import com.isc.edrak.pain.DomainAuthority;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * Where a qualified review is required, and whether this decision has one (ADR-103 amendment 2, the owner's ruling Q3
 * of 11 November 2026: "risk-sensitive governance rather than universal human approval").
 *
 * <p>The policy is configurable by area, decision type and risk class ({@code review_policy}, V175) and applies at the
 * boundary that needs it. Discovering and recording pain, a working core-pain hypothesis and the Helix-delegated
 * confirmation of a pain are decisions of their own; none is seeded with a requirement, so none waits for an expert.
 * The consequential regulated decision — handing a design to be built — is seeded with a qualified review in kyc, aml,
 * health-consultation, telemedicine and pension. A regulated label alone never gates anything: only a row does.
 *
 * <p>A qualified reviewer of an area is a domain expert authorized there for
 * {@link DomainAuthority#REVIEW_REGULATED_DECISION}, or a person whose function holds authority over the area. Never
 * EdrakQi itself, nor any automated path: where a review is required, an automatic decision is not the review.
 *
 * <p>{@code edrak.governance.review-policy.mode}: {@code WATCH} (default) audits what would be refused
 * ({@value #ACTION_WOULD_REFUSE}) and lets it through; {@code ENFORCE} refuses ({@value #REVIEW_REQUIRED}, 409).
 */
@Service
public class ReviewPolicy {

    public enum Decision { DISCOVER_PAIN, CORE_HYPOTHESIS, CONFIRM_PAIN, REGULATED_DECISION, EXECUTE_CAPABILITY }

    public enum Mode { WATCH, ENFORCE }

    public static final String REVIEW_REQUIRED = "QUALIFIED_REVIEW_REQUIRED";
    public static final String ACTION_WOULD_REFUSE = "REVIEW_POLICY_WOULD_REFUSE";
    public static final String ACTION_REFUSED = "REVIEW_POLICY_REFUSED";
    public static final String ACTION_REVIEWED = "REVIEW_POLICY_REVIEWED";

    /** A live requirement: the area, the decision, the risk class and why. */
    public record Requirement(String area, String decision, String riskClass, String reason, String source) {
    }

    /**
     * What the policy said of one decision.
     *
     * @param required the requirements that apply in these areas (empty: no review required)
     * @param reviewed the caller is a qualified reviewer of every area that requires one
     * @param allowed  the decision may go on (always, in WATCH)
     */
    public record Verdict(List<Requirement> required, boolean reviewed, boolean allowed, String mode) {
    }

    private final JdbcTemplate jdbc;
    private final AuthorityService authority;
    private final DomainAuthority domainAuthority;
    private final AuditService audit;
    private final Mode mode;

    public ReviewPolicy(JdbcTemplate jdbc, AuthorityService authority, DomainAuthority domainAuthority,
                        AuditService audit, @Value("${edrak.governance.review-policy.mode:WATCH}") String mode) {
        this.jdbc = jdbc;
        this.authority = authority;
        this.domainAuthority = domainAuthority;
        this.audit = audit;
        this.mode = Mode.valueOf(mode.strip().toUpperCase(Locale.ROOT));
    }

    public Mode mode() {
        return mode;
    }

    /** The live requirements for {@code decision} in any of {@code areas}. */
    @Transactional(readOnly = true)
    public List<Requirement> requirements(Collection<String> areas, Decision decision) {
        if (areas == null || areas.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                select area_code, decision_type, risk_class, reason, source from review_policy
                where retired_at is null and requirement = 'QUALIFIED_REVIEW' and decision_type = ?
                  and area_code = any(?) order by area_code""",
                (rs, n) -> new Requirement(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), decision.name(), areas.toArray(String[]::new));
    }

    /** Whether {@code caller} is a qualified reviewer of {@code area}; never a system or automated caller. */
    public boolean qualified(CallerIdentity caller, String area) {
        if (caller == null || caller.actorType() == ActorType.SYSTEM) {
            return false;
        }
        if (domainAuthority.authorizes(caller, List.of(area), DomainAuthority.REVIEW_REGULATED_DECISION).isPresent()) {
            return true;
        }
        return !caller.isAgent() && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                && authority.canValidate(caller, List.of(area));
    }

    /**
     * Asks the policy about {@code decision} in {@code areas}, taken by {@code caller} ({@code automatic} when EdrakQi or
     * Helix takes it with no person). Audits a requirement unmet; refuses it in ENFORCE.
     *
     * @throws RefusedException {@value #REVIEW_REQUIRED} in ENFORCE when a requirement is unmet
     */
    @Transactional
    public Verdict require(CallerIdentity caller, boolean automatic, Collection<String> areas, Decision decision,
                           String objectType, String objectRef, Long objectVersion) {
        var required = requirements(areas, decision);
        if (required.isEmpty()) {
            return new Verdict(List.of(), true, true, mode.name());
        }
        var reviewed = !automatic && required.stream().allMatch(r -> qualified(caller, r.area()));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("decision", decision.name());
        detail.put("areas", required.stream().map(Requirement::area).toList());
        detail.put("automatic", automatic);
        detail.put("mode", mode.name());
        if (reviewed) {
            audit.recordAllowed(caller, ACTION_REVIEWED, objectType, null, objectRef, objectVersion, detail);
            return new Verdict(required, true, true, mode.name());
        }
        if (mode == Mode.WATCH) {
            audit.recordAllowed(caller, ACTION_WOULD_REFUSE, objectType, null, objectRef, objectVersion, detail);
            return new Verdict(required, false, true, mode.name());
        }
        audit.recordDenied(caller, ACTION_REFUSED, objectType, null, objectRef, objectVersion, detail);
        var areasSaid = String.join(", ", required.stream().map(Requirement::area).toList());
        throw new RefusedException(REVIEW_REQUIRED, 409, (automatic
                ? "This decision is taken automatically, and in " + areasSaid + " it needs a qualified reviewer's: "
                : "In " + areasSaid + " this decision needs a qualified reviewer of the area: ")
                + required.getFirst().reason(),
                "A domain expert authorized to review regulated decisions there, or a person holding authority over "
                        + "the area, takes it.");
    }
}
