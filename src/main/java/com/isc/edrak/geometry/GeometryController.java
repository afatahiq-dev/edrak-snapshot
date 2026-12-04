package com.isc.edrak.geometry;

import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.semantic.EmbeddingModel;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Where the geometry leaves EdrakQi.
 *
 * <p>Under {@code /api/v1/admin} and behind the validate scope, because a
 * capture holds the exact text of a real question and is INTERNAL by
 * construction.
 *
 * <p><strong>It carries the geometry condition itself</strong>, and that is
 * not decoration. {@code @RestController} is meta-annotated
 * {@code @Component}, so without the condition this class would be
 * component-scanned and instantiated in every deployment whether the feature
 * were switched on or not — the exact thing AC-11 asks not to happen, and not
 * a hypothetical: booting the full application with the switch off failed on
 * precisely this, because a scanned controller wanted collaborators the
 * conditional configuration had not built. A {@code @Conditional} is evaluated
 * while scanning candidates, so with the switch off no bean definition is
 * registered and these routes do not exist.
 */
@RestController
@RequestMapping("/api/v1/admin/geometry")
@ConditionalOnProperty(prefix = "edrak.geometry", name = "enabled", havingValue = "true")
class GeometryController {

    private final GeometryExportService exports;
    private final GeometryProbeRunner probes;
    private final GeometryCaptureWriter writer;
    private final GeometryProperties properties;
    private final EmbeddingModel embeddingModel;
    private final CallerIdentityResolver callers;

    GeometryController(GeometryExportService exports, GeometryProbeRunner probes,
                       GeometryCaptureWriter writer, GeometryProperties properties,
                       EmbeddingModel embeddingModel, CallerIdentityResolver callers) {
        this.exports = exports;
        this.probes = probes;
        this.writer = writer;
        this.properties = properties;
        this.embeddingModel = embeddingModel;
        this.callers = callers;
    }

    /**
     * What is being captured, under which perception, and what has been lost.
     *
     * <p>The dropped and failed counts are the honest half: a bounded queue
     * that discards under load would otherwise produce an export with holes
     * in it that read as an enterprise falling silent.
     */
    @GetMapping("/status")
    Map<String, Object> status() {
        var stats = writer.stats();
        var status = new LinkedHashMap<String, Object>();
        status.put("enabled", true);
        status.put("recordText", properties.textRecorded());
        status.put("captureDocuments", properties.captureDocuments());
        status.put("written", stats.written());
        status.put("dropped", stats.dropped());
        status.put("failed", stats.failed());
        status.put("queued", stats.queued());
        status.put("vectorEncoding", "float32-le-base64");
        status.put("perception", embeddingModel.profile().asEvidence());
        return status;
    }

    /**
     * The captures, as newline-delimited JSON, streamed.
     *
     * <p>{@code curl -H 'Authorization: Bearer …'
     * '…/captures?caseId=chat-x' > run.ndjson} is the whole procedure.
     */
    @GetMapping(value = "/captures", produces = "application/x-ndjson")
    void captures(@RequestParam(required = false) String caseId,
                  @RequestParam(required = false) String runKind,
                  @RequestParam(required = false) String probeSet,
                  @RequestParam(required = false) String since,
                  @RequestParam(required = false) Integer limit,
                  @RequestParam(defaultValue = "base64") String vectors,
                  HttpServletResponse response) throws IOException {
        stream(new GeometryExportService.Query(caseId, runKind, probeSet,
                since == null || since.isBlank() ? null : Instant.parse(since), limit),
                vectors, name(caseId, probeSet), response);
    }

    /**
     * One conversation, turn by turn, in the order it happened.
     *
     * <p>The same rows as {@code /captures?caseId=…}; a separate route because
     * a SemanticTrajectory is the thing the directive names, and naming it
     * here is cheaper than explaining the query parameter every time.
     */
    @GetMapping(value = "/trajectories/{caseId}", produces = "application/x-ndjson")
    void trajectory(@PathVariable String caseId,
                    @RequestParam(defaultValue = "base64") String vectors,
                    HttpServletResponse response) throws IOException {
        stream(new GeometryExportService.Query(caseId, null, null, null, null),
                vectors, name(caseId, null), response);
    }

    /** Runs a prepared probe set; the vectors land in the capture table. */
    @PostMapping("/probes")
    GeometryProbeRunner.ProbeRunReport probe(@RequestBody ProbeSet set,
                                             @RequestParam(required = false) Integer topK) {
        return probes.run(set, callers.current(), topK);
    }

    /** Removes captures. A case, or everything older than an instant. */
    @DeleteMapping("/captures")
    Map<String, Object> purge(@RequestParam(required = false) String caseId,
                              @RequestParam(required = false) String before) {
        var deleted = exports.purge(caseId,
                before == null || before.isBlank() ? null : Instant.parse(before));
        return Map.of("deleted", deleted);
    }

    private void stream(GeometryExportService.Query query, String vectors, String filename,
                        HttpServletResponse response) throws IOException {
        response.setContentType("application/x-ndjson");
        response.setCharacterEncoding("UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + filename + "\"");
        // The count is the line count of the file that arrives. It cannot be
        // sent as a header: it is not known until the last line is written,
        // and by then the response is long committed.
        exports.export(query, vectors, response.getOutputStream());
    }

    private String name(String caseId, String probeSet) {
        var stem = caseId != null ? caseId : probeSet != null ? probeSet : "geometry";
        return stem.replaceAll("[^A-Za-z0-9._-]", "_") + ".ndjson";
    }
}
