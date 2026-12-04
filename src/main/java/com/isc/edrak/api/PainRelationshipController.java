package com.isc.edrak.api;

import com.isc.edrak.api.PainController.PainReasonRequest;
import com.isc.edrak.api.PainController.PainRelationshipResponse;
import com.isc.edrak.api.PainController.PainRequiredReasonRequest;
import com.isc.edrak.pain.PainOrigin;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainRelationType;
import com.isc.edrak.pain.PainRelationshipConfirmationRepository;
import com.isc.edrak.pain.ProposePainRelationshipCommand;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * {@code isc.pain} v1 edges over HTTP (ADR-046 amendment 1), and the edges of
 * one experience.
 *
 * <p>{@code GET /api/v1/experiences/{code}/pains} lives here rather than in
 * {@code ExperienceController}: it is a read of the Pain register, and no other
 * experience route ends in {@code /pains}, so the paths do not meet.
 */
@RestController
public class PainRelationshipController {

    private final PainRegister register;
    private final PainRelationshipConfirmationRepository confirmations;
    private final CallerIdentityResolver callerResolver;
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired
    void setJdbc(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PainRelationshipController(PainRegister register,
                                      PainRelationshipConfirmationRepository confirmations,
                                      CallerIdentityResolver callerResolver) {
        this.register = register;
        this.confirmations = confirmations;
        this.callerResolver = callerResolver;
    }

    @PostMapping("/api/v1/pain-relationships")
    @ResponseStatus(HttpStatus.CREATED)
    public PainRelationshipResponse propose(@RequestBody ProposePainRelationshipRequest request) {
        return PainRelationshipResponse.from(
                register.proposeRelationship(request.toCommand(), callerResolver.current()), confirmations);
    }

    /** Still PROPOSED in the answer until every affected area has confirmed. */
    @PostMapping("/api/v1/pain-relationships/{ref}/confirm")
    public PainRelationshipResponse confirm(@PathVariable String ref,
                                            @RequestBody(required = false) PainReasonRequest request) {
        var reason = request == null ? null : request.reason();
        return PainRelationshipResponse.from(
                register.confirmRelationship(ref, reason, callerResolver.current()), confirmations);
    }

    @PostMapping("/api/v1/pain-relationships/{ref}/reject")
    public PainRelationshipResponse reject(@PathVariable String ref,
                                           @Valid @RequestBody PainRequiredReasonRequest request) {
        return PainRelationshipResponse.from(
                register.rejectRelationship(ref, request.reason(), callerResolver.current()), confirmations);
    }

    /**
     * Unlinks a pain from an experience on demand (the owner, 3 December 2026): a person with confirming authority over
     * one of the link's areas — the Knowledge Office holds them all. The link is archived and marked unlinked; it is
     * never confirmed automatically again.
     */
    @PostMapping("/api/v1/pain-relationships/{ref}/unlink")
    public PainRelationshipResponse unlink(@PathVariable String ref,
                                           @Valid @RequestBody PainRequiredReasonRequest request) {
        return PainRelationshipResponse.from(
                register.unlinkRelationship(ref, request.reason(), callerResolver.current()), confirmations);
    }

    /** One pain link as the console lists it, with both ends in words and Helix's verdict when it was asked. */
    public record PainLinkRow(String publicId, String relationType, String state, String pain, String painStatement,
                              String painState, boolean painCore, String experience, String experienceCode,
                              String experienceName, String experienceState, List<String> areas,
                              String confirmationBasis, String confirmationRef, java.time.Instant confirmedAt,
                              String proposedBy, java.time.Instant proposedAt, String unlinkedBy,
                              java.time.Instant unlinkedAt, String unlinkReason, Boolean helixFelt,
                              String helixReason, String helixRef) {
    }

    /** A page of pain links, newest first, with the total in that state. */
    public record PainLinkPage(List<PainLinkRow> items, long total, int page, int size, String state) {
    }

    /**
     * Pain links in one state (the owner, 3 December 2026): {@code CONFIRMED} (the default), {@code PROPOSED}, or
     * {@code UNLINKED}; newest first. Proposed links are listed only to a caller who may read proposals; a link is left
     * out when its pain or experience is above the caller's clearance.
     */
    @GetMapping("/api/v1/pain-relationships")
    public PainLinkPage links(@org.springframework.web.bind.annotation.RequestParam(defaultValue = "CONFIRMED")
                              String state,
                              @org.springframework.web.bind.annotation.RequestParam(defaultValue = "0") int page,
                              @org.springframework.web.bind.annotation.RequestParam(defaultValue = "25") int size) {
        var caller = callerResolver.current();
        var wanted = state.strip().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("CONFIRMED", "PROPOSED", "UNLINKED").contains(wanted)) {
            throw new IllegalArgumentException("state is CONFIRMED, PROPOSED or UNLINKED.");
        }
        if ("PROPOSED".equals(wanted) && !caller.mayReadProposals()) {
            return new PainLinkPage(List.of(), 0, page, size, wanted);
        }
        var p = Math.max(0, page);
        var n = Math.max(1, Math.min(100, size));
        var where = "UNLINKED".equals(wanted) ? "r.unlinked_at is not null" : "r.state = '" + wanted + "'";
        var total = jdbc.queryForObject("select count(*) from pain_relationship r where " + where, Long.class);
        var rows = jdbc.queryForList("select r.public_id, r.relation_type, r.state, p.public_id as pain, "
                + "pv.statement, pv.state as pain_state, pv.classification as pain_class, "
                + "exists (select 1 from pain_core_ruling c where c.pain_id = r.pain_id and c.core "
                + "        and c.superseded_at is null) as core, "
                + "e.public_id as experience, e.code as experience_code, ev.name as experience_name, "
                + "ev.state as experience_state, ev.classification as experience_class, "
                + "array_to_string(r.affected_area_codes, ',') as areas, r.confirmation_basis, r.confirmation_ref, "
                + "r.confirmed_at, r.proposed_by, r.proposed_at, r.unlinked_by, r.unlinked_at, r.archive_reason, "
                + "h.weight->>'felt' as felt, h.weight->>'reason' as felt_reason, h.request_ref "
                + "from pain_relationship r join pain p on p.id = r.pain_id join experience e on e.id = r.experience_id "
                + "join lateral (select * from pain_version v where v.pain_id = r.pain_id "
                + "    order by v.version desc limit 1) pv on true "
                + "join lateral (select * from experience_version x where x.experience_id = r.experience_id "
                + "    order by (x.state = 'CONFIRMED') desc, x.version desc limit 1) ev on true "
                + "left join lateral (select s.weight, q.public_id as request_ref from enrichment_suggestion s "
                + "    join enrichment_request q on q.id = s.request_id where s.object_kind = 'PAIN_LINK' "
                + "    and s.object_ref = r.public_id order by s.created_at desc limit 1) h on true "
                + "where " + where + " order by coalesce(r.unlinked_at, r.confirmed_at, r.proposed_at) desc "
                + "limit ? offset ?", n, (long) p * n);
        var items = new java.util.ArrayList<PainLinkRow>();
        for (var r : rows) {
            if (!caller.mayRead(com.isc.edrak.common.Classification.valueOf((String) r.get("pain_class")))
                    || !caller.mayRead(com.isc.edrak.common.Classification.valueOf((String) r.get("experience_class")))) {
                continue;
            }
            var felt = r.get("felt") == null ? null : Boolean.valueOf((String) r.get("felt"));
            var areas = r.get("areas") == null ? List.<String>of() : List.of(((String) r.get("areas")).split(","));
            items.add(new PainLinkRow((String) r.get("public_id"), (String) r.get("relation_type"),
                    "UNLINKED".equals(wanted) ? "UNLINKED" : (String) r.get("state"), (String) r.get("pain"),
                    (String) r.get("statement"), (String) r.get("pain_state"), Boolean.TRUE.equals(r.get("core")),
                    (String) r.get("experience"), (String) r.get("experience_code"),
                    (String) r.get("experience_name"), (String) r.get("experience_state"), areas,
                    (String) r.get("confirmation_basis"), (String) r.get("confirmation_ref"),
                    instant(r.get("confirmed_at")), (String) r.get("proposed_by"), instant(r.get("proposed_at")),
                    (String) r.get("unlinked_by"), instant(r.get("unlinked_at")),
                    r.get("unlinked_at") == null ? null : (String) r.get("archive_reason"), felt,
                    (String) r.get("felt_reason"), (String) r.get("request_ref")));
        }
        return new PainLinkPage(items, total == null ? 0 : total, p, n, wanted);
    }

    private static java.time.Instant instant(Object o) {
        return o instanceof java.sql.Timestamp t ? t.toInstant()
                : o instanceof java.time.OffsetDateTime d ? d.toInstant() : null;
    }

    /** The edges of an experience whose pains the caller may read. */
    @GetMapping("/api/v1/experiences/{code}/pains")
    public List<PainRelationshipResponse> painsOfExperience(@PathVariable String code) {
        return register.relationshipsOfExperience(code, callerResolver.current()).stream()
                .map(edge -> PainRelationshipResponse.from(edge, confirmations)).toList();
    }

    public record ProposePainRelationshipRequest(PainRelationType relationType, String painRef,
                                                 String experienceRef, String evidenceQuote,
                                                 String speakerFunction, List<String> sourceRefs,
                                                 PainOrigin origin, String originRef) {

        ProposePainRelationshipCommand toCommand() {
            return new ProposePainRelationshipCommand(relationType, painRef, experienceRef, evidenceQuote,
                    speakerFunction, sourceRefs, origin, originRef);
        }
    }
}
