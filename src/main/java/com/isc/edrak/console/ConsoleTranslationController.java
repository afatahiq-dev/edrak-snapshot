package com.isc.edrak.console;

import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** The console asks for what it shows, in the person's language. Signed-in callers only; nothing governed is written. */
@RestController
@RequestMapping("/api/v1/console/translate")
@ConditionalOnProperty(prefix = "edrak.console", name = "enabled", havingValue = "true")
public class ConsoleTranslationController {

    public record Request(@NotEmpty List<String> texts, String to) {
    }

    private final ConsoleTranslationService translations;

    public ConsoleTranslationController(ConsoleTranslationService translations) {
        this.translations = translations;
    }

    @PostMapping
    public Map<String, List<String>> translate(@RequestBody Request request) {
        var lang = request.to() == null || request.to().isBlank() ? "ar" : request.to().toLowerCase();
        // One answer per text, in order: a blank stays blank, a long one is cut at the front.
        var texts = request.texts().stream().map(t -> t == null ? "" : t.length() > 6_000 ? t.substring(0, 6_000) : t).limit(200).toList();
        return Map.of("texts", translations.translate(texts, lang));
    }
}
