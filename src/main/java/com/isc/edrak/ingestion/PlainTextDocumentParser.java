package com.isc.edrak.ingestion;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Reads text-shaped formats directly: plain text, Markdown, CSV and JSON.
 *
 * <p>These need no document parser, and not routing them through one keeps the
 * common case free of a large dependency's failure modes. Structure inside them
 * is recovered by {@link SemanticSegmenter}, which understands headings, rows
 * and JSON pointers.
 */
@Component
public class PlainTextDocumentParser implements DocumentParser {

    static final String PARSER_NAME = "edrak-text";
    static final String PARSER_VERSION = "1.0";

    private static final Set<String> SUPPORTED = Set.of(
            "text/plain",
            "text/markdown",
            "text/csv",
            "application/json",
            "text/x-web-markdown");

    @Override
    public boolean supports(String mediaType) {
        return mediaType != null && SUPPORTED.contains(baseType(mediaType));
    }

    @Override
    public ParsedDocument parse(byte[] content, String mediaType, String filename) {
        var text = new String(content, StandardCharsets.UTF_8);
        return new ParsedDocument(mediaType, List.of(text), PARSER_NAME, PARSER_VERSION);
    }

    private String baseType(String mediaType) {
        var separator = mediaType.indexOf(';');
        return (separator < 0 ? mediaType : mediaType.substring(0, separator)).trim().toLowerCase();
    }
}
