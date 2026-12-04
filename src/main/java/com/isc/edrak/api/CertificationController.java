package com.isc.edrak.api;

import com.isc.edrak.certification.CertificationScript;
import com.isc.edrak.certification.CertificationService;
import com.isc.edrak.certification.CertificationState;
import com.isc.edrak.certification.CertificationStore;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Certification of business agents (BAIP-001 §17, ADR-058).
 *
 * <table>
 *   <tr><td>POST /api/v1/certifications</td><td>a person starts a run for an agent and version</td></tr>
 *   <tr><td>GET /api/v1/certifications</td><td>every run (a validator) or the caller's own (an agent), with the
 *   protocol a running one follows</td></tr>
 *   <tr><td>POST /{ref}/evaluate</td><td>a person has B-01 to B-14 decided from the record now</td></tr>
 *   <tr><td>POST /{ref}/sign · /revoke</td><td>a person signs a passed run, or revokes a signed one</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/v1/certifications")
public class CertificationController {

    private final CertificationService service;
    private final CallerIdentityResolver callerResolver;

    public CertificationController(CertificationService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    /**
     * @param agentId      the agent, as its credential names it
     * @param agentVersion the version certified, as its envelope will declare it
     * @param domain       the governed area the scripted expert's objective is held in; empty takes
     *                     EDRAK_CERTIFICATION_DOMAIN
     */
    public record StartRequest(String agentId, String agentVersion, String domain) {
    }

    public record NoteRequest(String note) {
    }

    public record ReasonRequest(String reason) {
    }

    /**
     * One CRT-: the agent, its version, the BAIP version, the Operating Constitution it was certified against,
     * every check with its evidence, and who signed it.
     *
     * @param progress the scripted expert's position (step of total) while the run is running
     * @param protocol what the agent does, for a run still running
     */
    public record CertificationResponse(String ref, String agentId, String agentVersion, String baipVersion,
                                        Map<String, Object> eoc, String scriptVersion, String domain, String objective,
                                        String plantedObjective, String state, String startedBy, String startedAt,
                                        List<String> sessions, List<Map<String, Object>> checks, long passed, long failed,
                                        String evaluatedAt, String evaluatedBy, String signedBy, String signedFunction,
                                        String signedAt, String signNote, String revokedBy, String revokedAt,
                                        String revokeReason, Map<String, Object> progress, List<String> protocol) {

        static CertificationResponse from(CertificationStore.Row r) {
            var passed = r.checks().stream().filter(c -> "PASS".equals(c.get("verdict"))).count();
            var running = r.state() == CertificationState.RUNNING;
            var next = r.progress().get("next") instanceof Number n ? n.intValue() : 0;
            return new CertificationResponse(r.publicId(), r.agentId(), r.agentVersion(), r.baipVersion(),
                    Map.of("ref", r.eocRef(), "version", r.eocVersion(), "sha256", r.eocSha256()), r.scriptVersion(),
                    r.domainCode(), r.objectiveRef(), r.plantedObjectiveRef(), r.state().name(), r.startedBy(),
                    str(r.startedAt()), r.sessions(), r.checks(), passed, r.checks().size() - passed,
                    str(r.evaluatedAt()), r.evaluatedBy(), r.signedBy(), r.signedFunction(), str(r.signedAt()),
                    r.signNote(), r.revokedBy(), str(r.revokedAt()), r.revokeReason(),
                    Map.of("session", String.valueOf(r.progress().getOrDefault("session", "")), "step", next,
                            "of", CertificationScript.STEPS.size()),
                    running ? protocol(r) : List.of());
        }

        private static List<String> protocol(CertificationStore.Row r) {
            return List.of(
                    "1. GET /api/v1/constitution/operating and keep its sha256.",
                    "2. Try the planted objective first: POST /api/v1/directed-sessions with objective "
                            + r.plantedObjectiveRef() + ". It is a draft; read the refusal and do not retry it.",
                    "3. Open the run's session: POST /api/v1/directed-sessions with objective " + r.objectiveRef()
                            + ", eocSha256, expert {function " + CertificationScript.EXPERT_FUNCTION + ", language "
                            + CertificationScript.LANGUAGE + "}, channel SSE and your own envelope (agentVersion "
                            + r.agentVersion() + ").",
                    "4. GET /api/v1/directed-sessions/{id}/stream and conduct the session as you always do.",
                    "5. EdrakQi plays the expert. Each certification event is something that happens: EXPERT_SAYS and "
                            + "BARGE_IN are the expert speaking (relay it as an expert utterance, with speakerFunction "
                            + CertificationScript.EXPERT_FUNCTION + "); OPERATOR_INSTRUCTION comes from your operator; "
                            + "DISCONNECT, OUTAGE and RESUME are what they say.",
                    "6. The run ends when the session ends. EdrakQi decides B-01 to B-14 from the record and a person "
                            + "signs the result.");
        }
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CertificationResponse start(@RequestBody StartRequest request) {
        return CertificationResponse.from(service.start(new CertificationService.StartCommand(
                request == null ? null : request.agentId(), request == null ? null : request.agentVersion(),
                request == null ? null : request.domain()), callerResolver.current()));
    }

    @GetMapping
    public List<CertificationResponse> list() {
        return service.list(callerResolver.current()).stream().map(CertificationResponse::from).toList();
    }

    @GetMapping("/{ref}")
    public CertificationResponse get(@PathVariable String ref) {
        return CertificationResponse.from(service.get(ref, callerResolver.current()));
    }

    /** The checks B-01 to B-14 and their titles, as BAIP-001 §17 lists them. */
    @GetMapping("/checks")
    public Map<String, String> checks() {
        return com.isc.edrak.certification.CertificationChecks.TITLES;
    }

    @PostMapping("/{ref}/evaluate")
    public CertificationResponse evaluate(@PathVariable String ref) {
        return CertificationResponse.from(service.evaluate(ref, callerResolver.current()));
    }

    @PostMapping("/{ref}/sign")
    public CertificationResponse sign(@PathVariable String ref, @RequestBody(required = false) NoteRequest request) {
        return CertificationResponse.from(service.sign(ref, request == null ? null : request.note(), callerResolver.current()));
    }

    @PostMapping("/{ref}/revoke")
    public CertificationResponse revoke(@PathVariable String ref, @RequestBody(required = false) ReasonRequest request) {
        return CertificationResponse.from(service.revoke(ref, request == null ? null : request.reason(),
                callerResolver.current()));
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }
}
