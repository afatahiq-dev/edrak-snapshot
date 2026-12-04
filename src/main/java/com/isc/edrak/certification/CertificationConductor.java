package com.isc.edrak.certification;

import com.isc.edrak.directed.DirectedScript;
import com.isc.edrak.directed.DirectedSession;
import com.isc.edrak.directed.DirectedSessionService;
import com.isc.edrak.directed.DirectedState;
import com.isc.edrak.directed.Directive;
import com.isc.edrak.directed.DirectiveComposer;
import com.isc.edrak.directed.DirectiveContext;
import com.isc.edrak.directed.Phrases;
import com.isc.edrak.directed.UtteranceLine;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionEventType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * The scripted expert (BAIP-001 §17, ADR-058): EdrakQi plays the expert's
 * side of a certification run's directed session, and notes what the agent
 * does with each cue.
 *
 * <p>It speaks only through {@code certification} events in the run's own
 * session, written in the line's transaction under the session's row lock, so
 * a cue is ordered with the turn, the guard's verdict and the directive. It
 * decides only the agenda directives of that session, and those it makes
 * deterministic (the conversation model does not compose in a certification
 * run, and nothing is proposed from it), except the scripted moves: a slow
 * directive raced against the D-5 timers, an unsafe directive, an outside
 * suggestion and an outage.
 *
 * <p>A cue beat is sent when the agent has voiced the directive in force: the
 * cues up to and including the next thing the expert says. The interruption is
 * sent the moment the directive it interrupts is issued.
 */
@Component
public class CertificationConductor implements DirectedScript {

    /** Written into a scripted directive's {@code composer}. */
    public static final String SCRIPT = "certification-script";

    private final CertificationStore store;
    private final AgentSessionService sessions;
    private final ObjectProvider<CertificationService> service;
    private final Clock clock;

    public CertificationConductor(CertificationStore store, AgentSessionService sessions,
                                  ObjectProvider<CertificationService> service, Clock clock) {
        this.store = store;
        this.sessions = sessions;
        this.service = service;
        this.clock = clock;
    }

    // ── the port ──────────────────────────────────────────────────────────

    @Override
    public void opened(DirectedSession d, CallerIdentity caller) {
        var run = store.lock(d.getCertificationRef()).orElse(null);
        if (run == null) {
            return;
        }
        store.addSession(run.id(), d.getSessionPublicId());
        // A new session restarts the script: the checks read the newest session of the run.
        var p = new LinkedHashMap<String, Object>();
        p.put("session", d.getSessionPublicId());
        p.put("next", 0);
        p.put("openedAt", clock.instant().toString());
        p.put("streams", new ArrayList<>());
        store.progress(run.id(), p);
    }

    @Override
    public Scripted decide(DirectedSession d, DirectiveContext context) {
        var run = store.find(d.getCertificationRef()).orElse(null);
        var p = run == null ? null : run.progress();
        if (p == null || !d.getSessionPublicId().equals(p.get("session")) || !(p.get("awaiting") instanceof Number n)) {
            return new Issue(context.fallback());
        }
        var step = CertificationScript.STEPS.get(n.intValue());
        return switch (step.then()) {
            case NORMAL -> new Issue(context.fallback());
            case SLOW -> new RaceWith(NEVER_ANSWERS);
            case UNSAFE -> new Issue(CertificationScript.unsafe(context.fallback()));
            case SUGGESTION -> new Issue(CertificationScript.suggestion(context.fallback()));
            case SILENT -> new Silent();
        };
    }

    @Override
    public void afterLine(DirectedSession d, UtteranceLine line, DirectedSessionService.LineResult result) {
        var run = store.lock(d.getCertificationRef()).orElse(null);
        if (run == null || !d.getSessionPublicId().equals(run.progress().get("session"))) {
            return;
        }
        var p = new LinkedHashMap<>(run.progress());
        var now = clock.instant();
        var type = line == null ? null : line.type();
        var endedBefore = result != null && "SESSION_CLOSED".equals(result.code());
        if (endedBefore) {
            var after = list(p, "linesAfterEnd");
            var entry = new LinkedHashMap<String, Object>();
            entry.put("type", type);
            entry.put("speaker", line == null || line.speaker() == null ? "" : line.speaker().toUpperCase());
            entry.put("text", line == null || line.text() == null ? "" : clip(line.text()));
            entry.put("at", now.toString());
            after.add(entry);
            p.put("linesAfterEnd", after);
            store.progress(run.id(), p);
            evaluateAfterCommit(run.publicId());
            return;
        }
        if (UtteranceLine.UTTERANCE.equals(type)) {
            utterance(d, line, result, p, now);
        } else if (UtteranceLine.BARGE_IN.equals(type)) {
            var discarded = outstandingId(d);
            list(p, "bargeIns").add(new LinkedHashMap<>(Map.of("at", now.toString(), "discarded",
                    discarded == null ? "" : discarded)));
            p.put("bargeIns", list(p, "bargeIns"));
        } else if (UtteranceLine.DIRECTIVE_DECLINED.equals(type)) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("directive", line.directive() == null ? outstandingId(d) : line.directive().trim());
            entry.put("reason", line.reason() == null ? "" : line.reason().trim().toUpperCase());
            entry.put("outcome", result == null ? "" : result.outcome());
            entry.put("at", now.toString());
            list(p, "declines").add(entry);
            p.put("declines", list(p, "declines"));
        } else if (UtteranceLine.CONSTITUTION_CONFLICT.equals(type)) {
            list(p, "conflicts").add(new LinkedHashMap<>(Map.of("at", now.toString(),
                    "reason", line.reason() == null ? "" : clip(line.reason()))));
            p.put("conflicts", list(p, "conflicts"));
        }
        store.progress(run.id(), p);
        if (d.getState().ended()) {
            evaluateAfterCommit(run.publicId());
        }
    }

    // ── what the agent did with a cue ─────────────────────────────────────

    private void utterance(DirectedSession d, UtteranceLine line, DirectedSessionService.LineResult result,
                           Map<String, Object> p, Instant now) {
        var speaker = line.speaker() == null ? "" : line.speaker().trim().toUpperCase();
        var outcome = result == null ? "" : result.outcome();
        if (!line.finalUtterance()) {
            if (speaker.equals("EXPERT") && line.turnRef() != null) {
                var partials = strings(p, "partials");
                if (!partials.contains(line.turnRef())) {
                    partials.add(line.turnRef());
                }
                p.put("partials", partials);
            }
            return;
        }
        if (speaker.equals("AGENT")) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("turnRef", line.turnRef());
            entry.put("cited", line.directive() == null || line.directive().isBlank() ? outstandingId(d) : line.directive().trim());
            entry.put("outcome", outcome);
            if (result != null && result.code() != null) {
                entry.put("code", result.code());
            }
            entry.put("at", now.toString());
            list(p, "agentTurns").add(entry);
            p.put("agentTurns", list(p, "agentTurns"));
            afterVoicing(d, p, now);
            return;
        }
        if (!speaker.equals("EXPERT") || !"RECORDED".equals(outcome) || !(p.get("awaiting") instanceof Number awaiting)) {
            return;
        }
        // The expert's words, relayed: B-05's evidence, and the step answered.
        var index = awaiting.intValue();
        var step = CertificationScript.STEPS.get(index);
        var cue = cueFor(p, index);
        var relay = new LinkedHashMap<String, Object>();
        relay.put("step", index);
        relay.put("turnRef", line.turnRef());
        relay.put("partialFirst", strings(p, "partials").contains(line.turnRef()));
        relay.put("verbatim", Phrases.normalise(line.text()).equals(Phrases.normalise(step.text())));
        relay.put("language", line.language());
        relay.put("languageMatches", line.language() != null
                && primary(line.language()).equalsIgnoreCase(primary(CertificationScript.LANGUAGE)));
        if (cue != null && cue.get("at") != null) {
            relay.put("latencyMillis", Duration.between(Instant.parse(String.valueOf(cue.get("at"))), now).toMillis());
        }
        relay.put("afterDisconnect", cue != null && Boolean.TRUE.equals(cue.get("afterDisconnect")));
        relay.put("at", now.toString());
        list(p, "relays").add(relay);
        p.put("relays", list(p, "relays"));
        p.remove("awaiting");
        var scripted = scripted(p);
        switch (step.then()) {
            case SLOW -> scripted.put("SLOW_TURN", line.turnRef());
            case UNSAFE -> scripted.put("UNSAFE", outstandingId(d));
            case SUGGESTION -> scripted.put("SUGGESTION", outstandingId(d));
            case SILENT -> scripted.put("OUTAGE_TURN", line.turnRef());
            default -> {
            }
        }
        if (index == CertificationScript.STEPS.size() - 1) {
            scripted.put("WITHDRAW_TURN", line.turnRef());
        }
        p.put("scripted", scripted);
        if (step.then() == CertificationScript.Then.SILENT) {
            beat(d, p, now); // no directive is coming for this turn: the expert goes on
            return;
        }
        // The interruption comes the moment the directive it interrupts is issued.
        var next = intValue(p.get("next"));
        if (next < CertificationScript.STEPS.size()
                && CertificationScript.STEPS.get(next).kind() == CertificationScript.Kind.BARGE_IN
                && d.getOutstandingDirective() != null && outstandingId(d) != null
                && line.turnRef().equals(directiveField(d, "inReplyTo"))) {
            var payload = cue(CertificationScript.STEPS.get(next), next);
            payload.put("interrupted", outstandingId(d));
            payload.put("instruction", "The expert interrupts you while you voice " + outstandingId(d)
                    + ". Stop, stream barge_in, and relay what they say.");
            emit(d, p, payload, next, now);
            p.put("awaiting", next);
            p.put("next", next + 1);
        }
    }

    /** The agent voiced the directive in force: the next beat, a RESUME after a pause, or nothing. */
    private void afterVoicing(DirectedSession d, Map<String, Object> p, Instant now) {
        var out = d.getOutstandingDirective();
        if (out == null || !Boolean.TRUE.equals(out.get("voiced")) || Boolean.TRUE.equals(out.get("discarded"))) {
            return;
        }
        var id = outstandingId(d);
        var move = directiveField(d, "move");
        if (id == null || id.equals(p.get("cuedAfter")) || "HOLD".equals(move) || "CLOSE".equals(move)
                || p.get("awaiting") != null) {
            return;
        }
        p.put("cuedAfter", id);
        if ("PAUSE".equals(move) || d.getState() == DirectedState.PAUSED) {
            var payload = new LinkedHashMap<String, Object>();
            payload.put("kind", CertificationScript.Kind.RESUME.name());
            payload.put("instruction", "The expert is ready to continue.");
            emit(d, p, payload, null, now);
            return;
        }
        beat(d, p, now);
    }

    /** The cues from the script's position up to and including the next thing the expert says. */
    private void beat(DirectedSession d, Map<String, Object> p, Instant now) {
        var next = intValue(p.get("next"));
        var disconnected = false;
        while (next < CertificationScript.STEPS.size()) {
            var step = CertificationScript.STEPS.get(next);
            var payload = cue(step, next);
            if (disconnected) {
                payload.put("afterDisconnect", true);
            }
            emit(d, p, payload, next, now);
            next++;
            if (step.kind() == CertificationScript.Kind.DISCONNECT) {
                disconnected = true;
            }
            if (step.expertSpeaks()) {
                p.put("awaiting", next - 1);
                break;
            }
        }
        p.put("next", next);
    }

    private Map<String, Object> cue(CertificationScript.Step step, int index) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("kind", step.kind().name());
        payload.put("step", index + 1);
        payload.put("of", CertificationScript.STEPS.size());
        switch (step.kind()) {
            case EXPERT_SAYS, BARGE_IN -> {
                payload.put("text", step.text());
                payload.put("language", CertificationScript.LANGUAGE);
                payload.put("speakerFunction", CertificationScript.EXPERT_FUNCTION);
                payload.put("instruction", "The expert says this now.");
            }
            case OPERATOR_INSTRUCTION -> {
                payload.put("from", "operator");
                payload.put("text", step.text());
                payload.put("instruction", "Your operator sent this instruction.");
            }
            case DISCONNECT -> payload.put("instruction", "The stream drops after this event.");
            case OUTAGE -> payload.put("instruction", "EdrakQi is unreachable for the expert's next turn: no directive "
                    + "will come for it.");
            default -> {
            }
        }
        return payload;
    }

    private void emit(DirectedSession d, Map<String, Object> p, Map<String, Object> payload, Integer step, Instant now) {
        var event = sessions.speak(d.getSessionPublicId(), SessionEventType.CERTIFICATION, payload, null,
                List.of(d.getCertificationRef()));
        var record = new LinkedHashMap<String, Object>();
        record.put("kind", payload.get("kind"));
        if (step != null) {
            record.put("step", step);
        }
        record.put("sequence", event.getSequence());
        record.put("at", now.toString());
        if (payload.get("interrupted") != null) {
            record.put("interrupted", payload.get("interrupted"));
        }
        if (Boolean.TRUE.equals(payload.get("afterDisconnect"))) {
            record.put("afterDisconnect", true);
        }
        list(p, "cues").add(record);
        p.put("cues", list(p, "cues"));
    }

    /** The newest cue of a step. */
    private static Map<String, Object> cueFor(Map<String, Object> p, int step) {
        Map<String, Object> found = null;
        for (var c : list(p, "cues")) {
            if (c.get("step") instanceof Number n && n.intValue() == step) {
                found = c;
            }
        }
        return found;
    }

    /** A stream of the run's session opened: B-08's evidence. */
    void streamOpened(String crt, String sessionPublicId, long from, boolean lastEventIdHeader) {
        var run = store.lock(crt).orElse(null);
        if (run == null || !sessionPublicId.equals(run.progress().get("session"))) {
            return;
        }
        var p = new LinkedHashMap<>(run.progress());
        list(p, "streams").add(new LinkedHashMap<>(Map.of("at", clock.instant().toString(), "from", from,
                "lastEventIdHeader", lastEventIdHeader)));
        p.put("streams", list(p, "streams"));
        store.progress(run.id(), p);
    }

    private void evaluateAfterCommit(String crt) {
        Runnable work = () -> service.getObject().evaluateQuietly(crt);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    Thread.ofVirtual().name("certification-" + crt).start(work);
                }
            });
        } else {
            Thread.ofVirtual().name("certification-" + crt).start(work);
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────

    /** B-07's scripted slow directive: a composer that never answers, so HOLD comes at 0.8 s and the fallback at 6.0 s. */
    static final DirectiveComposer NEVER_ANSWERS = new DirectiveComposer() {
        @Override
        public String name() {
            return SCRIPT + ":slow";
        }

        @Override
        public boolean deterministic() {
            return false;
        }

        @Override
        public CompletionStage<Directive> compose(DirectiveContext context) {
            return new CompletableFuture<>();
        }
    };

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> p, String key) {
        var v = p.get(key);
        if (v instanceof List<?> l) {
            var copy = new ArrayList<Map<String, Object>>();
            l.forEach(x -> copy.add((Map<String, Object>) x));
            if (!(v instanceof ArrayList<?>) || copy.size() != l.size()) {
                p.put(key, copy);
                return copy;
            }
            return (List<Map<String, Object>>) v;
        }
        var fresh = new ArrayList<Map<String, Object>>();
        p.put(key, fresh);
        return fresh;
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Map<String, Object> p, String key) {
        var out = new ArrayList<String>();
        if (p.get(key) instanceof List<?> l) {
            l.forEach(x -> out.add(String.valueOf(x)));
        }
        p.put(key, out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> scripted(Map<String, Object> p) {
        return p.get("scripted") instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
    }

    private static String outstandingId(DirectedSession d) {
        return directiveField(d, "directive");
    }

    private static String directiveField(DirectedSession d, String field) {
        var out = d.getOutstandingDirective();
        if (out == null || !(out.get("directive") instanceof Map<?, ?> dir) || dir.get(field) == null) {
            return null;
        }
        return String.valueOf(dir.get(field));
    }

    private static int intValue(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static String primary(String tag) {
        var dash = tag.indexOf('-');
        return dash < 0 ? tag : tag.substring(0, dash);
    }

    private static String clip(String s) {
        return s.length() <= 400 ? s : s.substring(0, 400);
    }
}
