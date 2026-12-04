package com.isc.edrak.aspectauthority;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.UUID;

/**
 * A capability confirms or refuses the readiness aspect in its own field; where none is bound, the fallback function
 * does (ADR-068). The dedicated door: {@code POST /api/v1/aspects/confirm|reject} and the MCP tools
 * {@code edrak.confirm_aspect} / {@code edrak.reject_aspect}.
 *
 * <p>One transaction: the authority is found, the knowledge lifecycle decides the version under it (the citation
 * gate, supersession and the validation record exactly as for a person), and the aspect decision is recorded — who,
 * by which path, for which aspect of which experience, under which map version — and audited as
 * {@code ASPECT_CONFIRMED} or {@code ASPECT_REJECTED} with the caller's own actor type.
 */
@Service
public class AspectConfirmationService {

    private final AspectAuthorityService authority;
    private final KnowledgeLifecycleService lifecycle;
    private final KnowledgeEntryRepository entries;
    private final KnowledgeVersionRepository versions;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AspectConfirmationService(AspectAuthorityService authority, KnowledgeLifecycleService lifecycle,
                                     KnowledgeEntryRepository entries, KnowledgeVersionRepository versions,
                                     AuditService audit, JdbcTemplate jdbc, Clock clock) {
        this.authority = authority;
        this.lifecycle = lifecycle;
        this.entries = entries;
        this.versions = versions;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The request, whichever surface carried it. */
    public record AspectDecisionCommand(String knowledgeRef, long version, String facet, String experienceRef,
                                        String note) {
    }

    /** What was decided, and on whose authority. */
    public record AspectDecision(String decision, String knowledgeRef, long version, String state, String facet,
                                 String experienceRef, String path, String capabilityClass, String registryId,
                                 String signedBy, String function, String mapRef) {
    }

    @Transactional
    public AspectDecision confirm(AspectDecisionCommand command, CallerIdentity caller) {
        var version = find(command);
        var grant = authority.authorize(version, command.facet(), command.experienceRef(), caller,
                AspectAuthorityService.ACTION_CONFIRM);
        var decided = lifecycle.confirmAsAspect(command.knowledgeRef(), command.version(), reasonOf(command, grant),
                grant, caller);
        return record("CONFIRMED", AspectAuthorityService.ACTION_CONFIRM, decided, grant, command, caller);
    }

    @Transactional
    public AspectDecision reject(AspectDecisionCommand command, CallerIdentity caller) {
        if (command.note() == null || command.note().isBlank()) {
            throw new IllegalArgumentException("Say why the aspect is refused: a refusal without a reason "
                    + "leaves the proposer nothing to answer.");
        }
        var version = find(command);
        var grant = authority.authorize(version, command.facet(), command.experienceRef(), caller,
                AspectAuthorityService.ACTION_REJECT);
        var decided = lifecycle.rejectAsAspect(command.knowledgeRef(), command.version(), reasonOf(command, grant),
                grant, caller);
        return record("REJECTED", AspectAuthorityService.ACTION_REJECT, decided, grant, command, caller);
    }

    private KnowledgeVersion find(AspectDecisionCommand command) {
        if (command.knowledgeRef() == null || command.knowledgeRef().isBlank()) {
            throw new IllegalArgumentException("Name the knowledge version: knowledgeRef and version.");
        }
        return entries.findByPublicId(command.knowledgeRef().trim())
                .flatMap(entry -> versions.findByEntryIdAndVersion(entry.getId(), command.version()))
                .orElse(null);
    }

    private static String reasonOf(AspectDecisionCommand command, AspectGrant grant) {
        var note = command.note() == null || command.note().isBlank() ? "" : " " + command.note().trim();
        return "As the " + grant.facet() + " aspect of " + grant.experienceRef() + " ("
                + (AspectGrant.PATH_CAPABILITY.equals(grant.path())
                ? "capability " + grant.registryId() + ", class " + grant.capabilityClass()
                : "fallback " + grant.signatoryFunction())
                + ", " + grant.mapRef() + ")." + note;
    }

    private AspectDecision record(String decision, String action, KnowledgeVersion decided, AspectGrant grant,
                                  AspectDecisionCommand command, CallerIdentity caller) {
        var publicId = decided.getEntry().getPublicId();
        jdbc.update("INSERT INTO aspect_confirmation (id, knowledge_version_id, knowledge_public_id, knowledge_version, "
                        + "facet_code, experience_ref, bound_by, decision, confirmed_by_kind, capability_class, registry_id, "
                        + "signatory_subject, signatory_function, actor_subject, map_ref, note, decided_at, correlation_id) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), decided.getId(), publicId, decided.getVersion(), grant.facet(), grant.experienceRef(),
                grant.boundBy(), decision, grant.path(), grant.capabilityClass(), grant.registryId(),
                grant.signatorySubject(), grant.signatoryFunction(), caller.subject(), grant.mapRef(),
                command.note(), Timestamp.from(clock.instant()), CorrelationId.current());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("facet", grant.facet());
        detail.put("experience", grant.experienceRef());
        detail.put("path", grant.path());
        detail.put("boundBy", grant.boundBy());
        if (grant.capabilityClass() != null) {
            detail.put("capabilityClass", grant.capabilityClass());
        }
        if (grant.registryId() != null) {
            detail.put("registryId", grant.registryId());
            // ADR-068 §3.2: the actor type is AGENT on the row; the class rides in the detail.
            detail.put("agentClass", com.isc.edrak.session.AgentClass.CAPABILITY_AGENT.name());
        }
        detail.put("function", String.valueOf(grant.signatoryFunction()));
        detail.put("mapRef", String.valueOf(grant.mapRef()));
        if (command.note() != null && !command.note().isBlank()) {
            detail.put("note", command.note());
        }
        audit.recordAllowed(caller, action, AuditService.OBJECT_KNOWLEDGE_VERSION, decided.getId(), publicId,
                decided.getVersion(), detail);
        return new AspectDecision(decision, publicId, decided.getVersion(), decided.getState().name(), grant.facet(),
                grant.experienceRef(), grant.path(), grant.capabilityClass(), grant.registryId(),
                grant.signatorySubject(), grant.signatoryFunction(), grant.mapRef());
    }
}
