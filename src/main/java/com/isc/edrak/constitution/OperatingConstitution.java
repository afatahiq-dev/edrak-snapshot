package com.isc.edrak.constitution;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * EOC-001, the EdrakQi Operating Constitution, as it stands (BAIP-001 B1,
 * decision D-1, ADR-054).
 *
 * <p>The articles are governed principles under the {@code operating} scope.
 * This assembles the confirmed ones into the one document every directed
 * session pins: a text, its edition and the sha256 of that text. The agent
 * acknowledges the hash when a session opens, and the hash is what a later
 * reader checks a session against, so it must be reproducible from the text
 * alone: the sha256 is of the UTF-8 bytes of {@link Snapshot#text()}, exactly
 * as served.
 *
 * <p>The text is rendered from the articles in code order (the codes are
 * numbered, {@code eoc-01-purpose}, so code order is article order):
 *
 * <pre>
 * EOC-001 The EdrakQi Operating Constitution
 * Edition 1.0
 *
 * ## Article 1: Purpose
 * Rule. ...
 * Test. ...
 * Breaches.
 * - ...
 * </pre>
 *
 * <p>The edition is the highest edition among the confirmed articles: amending
 * one article under edition 1.1 makes the document 1.1. Nothing here is cached;
 * it is one indexed read, and a cache would be one more place for the pinned
 * hash and the confirmed articles to disagree.
 */
@Service
public class OperatingConstitution {

    public static final String DOCUMENT = "EOC-001";
    static final String HEADING = "EOC-001 The EdrakQi Operating Constitution";

    /** One article as served. {@code rule}, {@code test} and {@code breaches} are the principle's fields. */
    public record Article(String publicId, String code, long version, String edition, String title,
                          String rule, String test, List<String> breaches, String contentHash,
                          String classification) {
    }

    /**
     * @param ref the citation form, {@code EOC-001@1.0}, which objectives and directives carry
     */
    public record Snapshot(String document, String version, String ref, String sha256, String text,
                           List<Article> articles, Instant adoptedAt, Classification classification) {
    }

    private final ConstitutionService constitution;

    public OperatingConstitution(ConstitutionService constitution) {
        this.constitution = constitution;
    }

    /** The Operating Constitution in force, or empty when no article of it is confirmed. */
    @Transactional(readOnly = true)
    public Optional<Snapshot> current() {
        var confirmed = constitution.confirmedPrinciplesInScope(ConstitutionService.SCOPE_OPERATING);
        if (confirmed.isEmpty()) {
            return Optional.empty();
        }
        var edition = confirmed.stream().map(ConstitutionVersion::getEdition).filter(Objects::nonNull)
                .max(OperatingConstitution::compareEditions).orElse("0.0");
        var text = render(edition, confirmed);
        var articles = confirmed.stream().map(v -> new Article(v.getPrinciple().getPublicId(),
                v.getPrinciple().getCode(), v.getVersion(), v.getEdition(), v.getTitle(), v.getInterpretation(),
                v.getNormativeTest(), v.getAntiPatterns(), v.getContentHash(), v.getClassification().name())).toList();
        var adoptedAt = confirmed.stream().map(ConstitutionVersion::getValidatedAt).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        var classification = confirmed.stream().map(ConstitutionVersion::getClassification)
                .reduce(Classification.PUBLIC, (a, b) -> a.isAtLeastAsSensitiveAs(b) ? a : b);
        return Optional.of(new Snapshot(DOCUMENT, edition, DOCUMENT + "@" + edition,
                ContentHash.sha256Hex(text), text, articles, adoptedAt, classification));
    }

    /** The canonical text: what is served and what is hashed. Line ends are {@code \n}. */
    static String render(String edition, List<ConstitutionVersion> articles) {
        var out = new StringBuilder();
        out.append(HEADING).append('\n').append("Edition ").append(edition).append('\n');
        for (var article : articles) {
            out.append('\n').append("## ").append(article.getTitle()).append('\n');
            out.append("Rule. ").append(article.getInterpretation()).append('\n');
            if (article.getNormativeTest() != null && !article.getNormativeTest().isBlank()) {
                out.append("Test. ").append(article.getNormativeTest()).append('\n');
            }
            if (!article.getAntiPatterns().isEmpty()) {
                out.append("Breaches.").append('\n');
                article.getAntiPatterns().forEach(b -> out.append("- ").append(b).append('\n'));
            }
        }
        return out.toString();
    }

    /** "1.10" is later than "1.9". */
    static int compareEditions(String a, String b) {
        var x = a.split("\\.");
        var y = b.split("\\.");
        var major = Integer.compare(Integer.parseInt(x[0]), Integer.parseInt(y[0]));
        return major != 0 ? major : Integer.compare(Integer.parseInt(x[1]), Integer.parseInt(y[1]));
    }
}
