package com.isc.edrak.pain.revelation;

import com.isc.edrak.session.intervention.InterventionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ADR-106 §3: a request opened for a run the agent reported from a session is also told in that session, as a
 * {@code PAIN_REVELATION_REQUEST} on its event stream, so an agent that reconnects sees it on resume. After the
 * request's commit; telling never fails the report. Hourly, requests past their time lapse.
 */
@Component
public class PainRevelationNotice {

    private static final Logger log = LoggerFactory.getLogger(PainRevelationNotice.class);

    private final PainRevelations revelations;
    private final ObjectProvider<InterventionService> interventions;
    private final Clock clock;

    public PainRevelationNotice(PainRevelations revelations, ObjectProvider<InterventionService> interventions,
                                Clock clock) {
        this.revelations = revelations;
        this.interventions = interventions;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRequested(PainRevelations.Requested requested) {
        if (requested.sessionId() == null || interventions.getIfAvailable() == null) {
            return;
        }
        try {
            tell(requested.ref(), requested.sessionId());
        } catch (RuntimeException failure) {
            log.warn("{}: {} was not told in the session: {}", requested.sessionId(), requested.ref(),
                    failure.getMessage());
        }
    }

    void tell(String ref, String sessionId) {
        var request = revelations.find(ref).orElse(null);
        if (request == null || !"OPEN".equals(request.state())) {
            return;
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("request", request.ref());
        detail.put("experience", request.experience());
        detail.put("experienceVersion", request.experienceVersion());
        if (request.episode() != null) {
            detail.put("episode", request.episode());
        }
        if (request.terminalStep() != null) {
            detail.put("terminalStep", request.terminalStep());
        }
        if (request.failedFor() != null) {
            detail.put("failedFor", request.failedFor());
        }
        if (request.whatWentWrong() != null) {
            detail.put("whatWentWrong", request.whatWentWrong());
        }
        detail.put("lapsesAt", request.lapsesAt());
        if (request.noPain()) {
            tellHeld(request, sessionId, detail);
            return;
        }
        var message =("%s failed the customer (%s%s). EdrakQi asks you to reveal the pain behind it: ask the person "
                + "what went wrong for them, and bring it with edrak.propose_pain, answersRequest=%s, their words as "
                + "the statement and in evidence. A pain already met in %s is reaffirmed, not revealed again "
                + "(edrak.recall_pains, experienceRef=%s).").formatted(request.experience(), request.episode(),
                request.terminalStep() == null ? "" : ", stopped at " + request.terminalStep(), request.ref(),
                request.experience(), request.experience());
        interventions.getObject().raiseOnRecord(sessionId, new InterventionService.Request(
                PainRevelations.INTERVENTION_TYPE, InterventionService.ACTION,
                "an agent reported a run that failed the customer; EdrakQi delegates revealing its pain (ADR-106)",
                message, List.of(request.ref(), request.experience()), List.of(request.episode()), "OPEN", "CLARIFY",
                null, List.of(), clock.instant(), detail));
    }

    /**
     * An experience recorded with no pain (the owner's rule, 11 December 2026): the agent is asked to find, with the
     * people it serves, the pain the experience removes. Helix's pain suggestions about it are named as questions to
     * ask the person, never as the answer: only the person's words reveal it.
     */
    private void tellHeld(PainRevelations.Request request, String sessionId, Map<String, Object> detail) {
        var suggested = suggestions == null ? List.<String>of() : suggestions.getIfAvailable() == null ? List.<String>of()
                : suggestions.getIfAvailable().queryForList("""
                        select public_id from helix_suggestion where experience_ref = ? and kind = 'PAIN'
                        order by created_at desc limit 3""", String.class, request.experience());
        detail.put("occasion", PainRevelations.OCCASION_NO_PAIN);
        if (!suggested.isEmpty()) {
            detail.put("helixSuggestions", suggested);
        }
        var message = ("%s is held: it is on the record with no pain, and EdrakQi manufactures no experience before "
                + "its pain is found. Ask the people you serve in this area what goes wrong for them in it, and bring "
                + "the pain with edrak.propose_pain, answersRequest=%s, their words as the statement and in evidence."
                + "%s A pain already on the list is reaffirmed, not brought again (edrak.recall_pains).")
                .formatted(request.experience(), request.ref(), suggested.isEmpty() ? ""
                        : " Helix has suggested pains met in experiences like it (" + String.join(", ", suggested)
                        + ", edrak.recall_suggestions): ask the person about them openly, never read them back as "
                        + "theirs.");
        var links = new java.util.ArrayList<String>(List.of(request.ref(), request.experience()));
        links.addAll(suggested);
        interventions.getObject().raiseOnRecord(sessionId, new InterventionService.Request(
                PainRevelations.INTERVENTION_TYPE, InterventionService.ACTION,
                "an experience on the record has no pain; EdrakQi asks for it before anything is manufactured "
                        + "(the owner's rule, 11 December 2026)",
                message, links, List.of(), "OPEN", "CLARIFY", null, List.of(), clock.instant(), detail));
    }

    /** Helix's suggestions are read for the ask; absent in narrow tests. */
    private ObjectProvider<org.springframework.jdbc.core.JdbcTemplate> suggestions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSuggestions(ObjectProvider<org.springframework.jdbc.core.JdbcTemplate> suggestions) {
        this.suggestions = suggestions;
    }

    @Scheduled(fixedDelayString = "${edrak.pain.revelation.lapse-every:PT1H}",
            initialDelayString = "${edrak.pain.revelation.lapse-initial-delay:PT7M}")
    void lapseDue() {
        try {
            var n = revelations.lapse();
            if (n > 0) {
                log.info("{} pain revelation request(s) lapsed unanswered.", n);
            }
        } catch (RuntimeException failure) {
            log.warn("Pain revelation requests were not lapsed: {}", failure.getMessage());
        }
    }
}
