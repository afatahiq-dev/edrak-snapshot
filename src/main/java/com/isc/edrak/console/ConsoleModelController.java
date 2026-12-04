package com.isc.edrak.console;

import com.isc.edrak.console.model.SwitchableConversationModel;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** The conversation's model, chosen from the console by a person who may validate; keys stay in the environment. */
@RestController
@RequestMapping("/api/v1/console/model")
@ConditionalOnProperty(prefix = "edrak.console.chat", name = "enabled", havingValue = "true")
public class ConsoleModelController {

    /** ISC's own enterprise, which writes ISC's conversations by default. */
    static final String ENTERPRISE_PROVIDER = "labeeb";

    public record Switch(String provider, String model) {
    }

    /**
     * ISC's one endpoint for language (ADR-047). The bearer is written, never
     * read back: it is sealed in the same vault the MCP endpoints use.
     */
    public record Endpoint(String baseUrl, String model, String dialect, String label, String bearer) {
    }

    /** Which registered MCP renders the console's Arabic; a null endpoint hands it back to the conversation's model. */
    public record Renderer(String endpoint, String tool) {
    }

    private final SwitchableConversationModel model;
    private final com.isc.edrak.console.model.UnifiedEndpointStore endpoints;
    private final CallerIdentityResolver callerResolver;
    private final TranslationRenderer renderer;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.ecosystem.McpDirectoryService> directory;
    private final org.springframework.beans.factory.ObjectProvider<ConsoleTranslationService> translations;

    public ConsoleModelController(SwitchableConversationModel model, com.isc.edrak.console.model.UnifiedEndpointStore endpoints,
                                  CallerIdentityResolver callerResolver, TranslationRenderer renderer,
                                  org.springframework.beans.factory.ObjectProvider<com.isc.edrak.ecosystem.McpDirectoryService> directory,
                                  org.springframework.beans.factory.ObjectProvider<ConsoleTranslationService> translations) {
        this.model = model;
        this.endpoints = endpoints;
        this.callerResolver = callerResolver;
        this.renderer = renderer;
        this.directory = directory;
        this.translations = translations;
    }

    @GetMapping
    public Map<String, Object> current() {
        var out = new java.util.LinkedHashMap<>(model.describe());
        var chosen = renderer.choice().orElse(null);
        var dir = directory.getIfAvailable();
        var candidates = new java.util.ArrayList<Map<String, Object>>();
        // An endpoint that generates text but is not yet ready is listed too, with
        // what it waits for: a dropdown that is simply empty tells a person who has
        // just connected a server that nothing happened, which is not what happened.
        var almost = new java.util.ArrayList<Map<String, Object>>();
        if (dir != null) {
            var consultable = dir.consultable().stream().map(e -> e.id()).collect(java.util.stream.Collectors.toSet());
            for (var e : dir.all(callerResolver.current())) {
                var discovered = new java.util.ArrayList<String>();
                var tools = e.discovery() == null ? null : e.discovery().get("tools");
                if (tools instanceof java.util.List<?> list) {
                    for (var t : list) {
                        if (t instanceof Map<?, ?> m && m.get("name") instanceof String name && TranslationRenderer.generatesText(name)) {
                            discovered.add(name);
                        }
                    }
                }
                for (var tool : e.consultTools()) {
                    if (TranslationRenderer.generatesText(tool) && !discovered.contains(tool)) {
                        discovered.add(tool);
                    }
                }
                for (var tool : discovered) {
                    var allowed = e.consultTools().contains(tool);
                    var ready = allowed && consultable.contains(e.id());
                    var row = new java.util.LinkedHashMap<String, Object>();
                    row.put("endpoint", e.id().toString());
                    row.put("name", e.name());
                    row.put("tool", tool);
                    if (ready) {
                        candidates.add(row);
                    } else {
                        row.put("why", !consultable.contains(e.id())
                                ? "its credential is not kept, so EdrakQi cannot consult it unattended"
                                : "EdrakQi is not allowed to use " + tool + " on it");
                        almost.add(row);
                    }
                }
            }
        }
        out.put("arabic", Map.of(
                "renderedBy", chosen == null ? "" : chosen.endpoint().toString(),
                "tool", chosen == null ? TranslationRenderer.DEFAULT_TOOL : chosen.tool(),
                "candidates", candidates, "almost", almost));
        return out;
    }

    /**
     * Who renders the console's Arabic. A model that only generates text
     * cannot carry a conversation but is enough for this (ADR-047); an empty
     * endpoint hands the pass back to the conversation's model.
     */
    @PutMapping("/arabic")
    public Map<String, Object> arabic(@RequestBody Renderer request) {
        var caller = validator("Choosing who renders the console in Arabic");
        var endpoint = request == null || request.endpoint() == null || request.endpoint().isBlank()
                ? null : java.util.UUID.fromString(request.endpoint().strip());
        renderer.choose(endpoint, request == null ? null : request.tool(), caller.subject());
        return current();
    }

    /** One sentence through whoever renders the Arabic now, so a person sees it before trusting it. */
    @org.springframework.web.bind.annotation.PostMapping("/arabic/try")
    public Map<String, Object> tryArabic() {
        validator("Trying the Arabic pass");
        var service = translations.getIfAvailable();
        if (service == null) {
            throw new IllegalStateException("The console's Arabic pass is not available on this instance.");
        }
        var samples = java.util.List.of("Confirm or reject it", "The experience is whole: every facet is on the record.");
        var started = System.nanoTime();
        var out = service.translate(samples, "ar");
        return Map.of("english", samples, "arabic", out, "tookMs", (System.nanoTime() - started) / 1_000_000);
    }

    @PutMapping
    public Map<String, Object> change(@RequestBody Switch request) {
        var caller = validator("Changing the conversation's model");
        awayFromTheEnterpriseNeedsTheKnowledgeOffice(request.provider(), caller);
        model.switchTo(request.provider(), request.model(), caller.subject());
        return model.describe();
    }

    /**
     * ISC's conversations are written by ISC's own enterprise.
     *
     * <p>The owner's direction of 25 September: all conversational traffic goes
     * to LabeebLLM and stays there; another model may be picked on demand, and
     * only on the Knowledge Office's approval. So moving the conversation off
     * the enterprise is not an ordinary console act — it puts ISC's words in
     * someone else's hands, and the function that answers for what ISC knows is
     * the one that may decide it. Moving it back needs no one's permission.
     */
    private void awayFromTheEnterpriseNeedsTheKnowledgeOffice(String provider, CallerIdentity caller) {
        var asked = provider == null ? "" : provider.strip().toLowerCase(java.util.Locale.ROOT);
        if (asked.isEmpty() || asked.equals(ENTERPRISE_PROVIDER)) {
            return;
        }
        var function = caller.function() == null ? "" : caller.function().strip().toUpperCase(java.util.Locale.ROOT);
        if (!"KNOWLEDGE_OFFICE".equals(function)) {
            throw new NotAuthorizedException("ISC's conversations are written by its own enterprise (" + ENTERPRISE_PROVIDER
                    + "). Choosing " + asked + " instead is the Knowledge Office's to approve; you hold "
                    + (function.isEmpty() ? "no function" : function) + ".");
        }
    }

    /** Where ISC's one endpoint for language lives, and what it serves. Setting it clears its last check. */
    @PutMapping("/endpoint")
    public Map<String, Object> endpoint(@RequestBody Endpoint request) {
        var caller = validator("Setting ISC's endpoint for language");
        endpoints.set(request.baseUrl(), request.model(), request.dialect(), request.label(), request.bearer(), caller.subject());
        return model.describe();
    }

    /**
     * What the endpoint serves, asked of the endpoint. An address and a bearer
     * are usually all anyone is handed; the model id is the endpoint's to say.
     * Nothing is stored by asking — the bearer in the request is used if one is
     * given, otherwise the sealed one.
     */
    @org.springframework.web.bind.annotation.PostMapping("/models")
    public Map<String, Object> models(@RequestBody Endpoint request) {
        validator("Asking an endpoint which models it serves");
        var stored = endpoints.endpoint();
        var baseUrl = request != null && request.baseUrl() != null && !request.baseUrl().isBlank()
                ? request.baseUrl() : stored.baseUrl();
        var bearer = request != null && request.bearer() != null && !request.bearer().isBlank()
                ? request.bearer() : endpoints.credential();
        return Map.of("baseUrl", baseUrl == null ? "" : baseUrl,
                "models", com.isc.edrak.console.model.UnifiedModelDirectory.list(baseUrl, bearer));
    }

    /** A person clears the language endpoint: address, model, sealed bearer and check. */
    @org.springframework.web.bind.annotation.DeleteMapping("/endpoint")
    public Map<String, Object> forget() {
        var caller = validator("Clearing ISC's endpoint for language");
        endpoints.forget(caller.subject());
        return current();
    }

    /**
     * Try it, without switching to it: does it answer, do the words arrive as
     * they are written, does it call a tool, does it speak Iraqi Arabic. The
     * conversation may be switched to it only once this passes.
     */
    @org.springframework.web.bind.annotation.PostMapping("/check")
    public Map<String, Object> check() {
        var caller = validator("Checking a model");
        var report = model.check(caller.subject());
        return Map.of("report", report, "model", model.describe());
    }

    private com.isc.edrak.security.CallerIdentity validator(String act) {
        var caller = callerResolver.current();
        if (caller.isAgent() || !caller.mayReadProposals()) {
            throw new NotAuthorizedException(act + " is a validator's act on the console; an agent or a reader may not.");
        }
        return caller;
    }
}
