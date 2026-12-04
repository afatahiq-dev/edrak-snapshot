package com.isc.edrak.blueprint;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The Experience Blueprint over REST (V149). A person with confirmation authority over the experience's areas issues
 * one to review before the hand-off (the hand-off issues one itself); anyone who may read the experience version reads
 * its blueprints.
 */
@RestController
public class BlueprintController {

    private final BlueprintService blueprints;
    private final CallerIdentityResolver callerResolver;

    public BlueprintController(BlueprintService blueprints, CallerIdentityResolver callerResolver) {
        this.blueprints = blueprints;
        this.callerResolver = callerResolver;
    }

    /** @param version the confirmed version; omitted, whichever is confirmed */
    public record IssueBlueprint(Long version) {
    }

    /** Issues the blueprint of the confirmed version: a new version when its content changed, else the latest. */
    @PostMapping("/api/v1/experiences/{reference}/blueprints")
    @ResponseStatus(HttpStatus.CREATED)
    public BlueprintService.BlueprintView issueBlueprint(@PathVariable String reference, @RequestBody(required = false) IssueBlueprint body) {
        var caller = callerResolver.current();
        var issued = blueprints.issue(reference, body == null ? null : body.version(), caller);
        return blueprints.view(issued.version());
    }

    /** Every version of the experience's blueprint, newest first, each with the build request citing it. */
    @GetMapping("/api/v1/experiences/{reference}/blueprints")
    public List<BlueprintService.BlueprintListed> listBlueprints(@PathVariable String reference) {
        return blueprints.list(reference, callerResolver.current());
    }

    /** One version whole: its content and the SHA-256 of the content's canonical JSON. */
    @GetMapping("/api/v1/blueprints/{blueprint}/versions/{version}")
    public BlueprintService.BlueprintView readBlueprintVersion(@PathVariable String blueprint, @PathVariable long version) {
        return blueprints.read(blueprint, version, callerResolver.current());
    }
}
