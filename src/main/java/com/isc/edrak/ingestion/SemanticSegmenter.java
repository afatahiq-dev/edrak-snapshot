package com.isc.edrak.ingestion;

import com.isc.edrak.source.LocatorType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Divides a parsed document at semantic boundaries (specification section 8,
 * stage "Segment by semantic boundary").
 *
 * <p>Not fixed-size chunking. Section 8.1 insists that fragments are evidence,
 * and evidence has to be citable: a reviewer needs "section 7.2" or "page 3,
 * paragraph 2", not "characters 4096-8192". So the boundary is whatever the
 * format actually offers — headings and paragraphs in prose, pages in a PDF,
 * rows in a CSV, top-level members in JSON — and the locator records it in the
 * form section 7 asks for.
 */
@Component
public class SemanticSegmenter {

    /** Spans shorter than this carry no citable claim; they are page furniture. */
    private static final int MINIMUM_SEGMENT_LENGTH = 40;
    private static final int MAXIMUM_SEGMENT_LENGTH = 4000;

    private static final Pattern MARKDOWN_HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\n\\s*\\n");

    public List<SourceSegment> segment(ParsedDocument document) {
        var baseType = baseType(document.mediaType());
        if ("text/csv".equals(baseType)) {
            return segmentCsv(single(document));
        }
        if ("application/json".equals(baseType)) {
            return segmentJson(single(document));
        }
        if (document.hasPageStructure()) {
            return segmentPages(document.pages());
        }
        return segmentProse(single(document), null);
    }

    /** Pages keep their number, so a citation survives re-extraction. */
    private List<SourceSegment> segmentPages(List<String> pages) {
        var segments = new ArrayList<SourceSegment>();
        for (var pageIndex = 0; pageIndex < pages.size(); pageIndex++) {
            var pageNumber = pageIndex + 1;
            var paragraphs = paragraphsOf(pages.get(pageIndex));
            for (var paragraphIndex = 0; paragraphIndex < paragraphs.size(); paragraphIndex++) {
                var text = paragraphs.get(paragraphIndex);
                if (isCitable(text)) {
                    segments.add(new SourceSegment(
                            LocatorType.PAGE,
                            "p.%d/%s%d".formatted(pageNumber, "¶", paragraphIndex + 1),
                            truncate(text)));
                }
            }
        }
        return segments;
    }

    /**
     * Prose keeps its heading context: a paragraph under "3.2 Enhanced due
     * diligence" is cited under that heading, which is how policy documents are
     * referred to in practice.
     */
    private List<SourceSegment> segmentProse(String text, String initialHeading) {
        var segments = new ArrayList<SourceSegment>();
        var currentHeading = initialHeading;
        var paragraphIndex = 0;
        for (var block : paragraphsOf(text)) {
            var headingMatcher = MARKDOWN_HEADING.matcher(block.strip());
            if (headingMatcher.matches()) {
                currentHeading = headingMatcher.group(2).strip();
                paragraphIndex = 0;
                continue;
            }
            paragraphIndex++;
            if (!isCitable(block)) {
                continue;
            }
            if (currentHeading == null) {
                segments.add(new SourceSegment(
                        LocatorType.PARAGRAPH, "¶" + paragraphIndex, truncate(block)));
            } else {
                segments.add(new SourceSegment(
                        LocatorType.HEADING,
                        "%s/%s%d".formatted(currentHeading, "¶", paragraphIndex),
                        truncate(block)));
            }
        }
        return segments;
    }

    /** One segment per data row; the header row is the column context, not a claim. */
    private List<SourceSegment> segmentCsv(String text) {
        var segments = new ArrayList<SourceSegment>();
        var lines = text.lines().filter(line -> !line.isBlank()).toList();
        if (lines.isEmpty()) {
            return segments;
        }
        var header = lines.getFirst();
        for (var index = 1; index < lines.size(); index++) {
            segments.add(new SourceSegment(
                    LocatorType.ROW,
                    "row " + index,
                    truncate(header + "\n" + lines.get(index))));
        }
        return segments;
    }

    /**
     * One segment per top-level member, addressed by JSON pointer. Parsed by
     * brace depth rather than a JSON library: the input is untrusted and this
     * stage only needs boundaries, not a materialised object graph.
     */
    private List<SourceSegment> segmentJson(String text) {
        var segments = new ArrayList<SourceSegment>();
        var trimmed = text.strip();
        if (trimmed.isEmpty()) {
            return segments;
        }
        var isArray = trimmed.startsWith("[");
        var depth = 0;
        var memberStart = -1;
        var memberIndex = 0;
        var inString = false;
        var escaped = false;
        for (var position = 0; position < trimmed.length(); position++) {
            var character = trimmed.charAt(position);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (character == '\\' && inString) {
                escaped = true;
                continue;
            }
            if (character == '"') {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (character == '{' || character == '[') {
                depth++;
                if (depth == 2 && memberStart < 0) {
                    memberStart = position;
                }
            } else if (character == '}' || character == ']') {
                depth--;
                if (depth == 1 && memberStart >= 0) {
                    var member = trimmed.substring(memberStart, position + 1);
                    if (isCitable(member)) {
                        segments.add(new SourceSegment(
                                LocatorType.JSON_POINTER,
                                isArray ? "/" + memberIndex : "/" + memberIndex,
                                truncate(member)));
                    }
                    memberIndex++;
                    memberStart = -1;
                }
            }
        }
        if (segments.isEmpty() && isCitable(trimmed)) {
            segments.add(new SourceSegment(LocatorType.JSON_POINTER, "/", truncate(trimmed)));
        }
        return segments;
    }

    private List<String> paragraphsOf(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return PARAGRAPH_BREAK.splitAsStream(text)
                .map(String::strip)
                .filter(block -> !block.isEmpty())
                .toList();
    }

    private boolean isCitable(String text) {
        return text != null && text.strip().length() >= MINIMUM_SEGMENT_LENGTH;
    }

    private String truncate(String text) {
        var stripped = text.strip();
        return stripped.length() <= MAXIMUM_SEGMENT_LENGTH
                ? stripped
                : stripped.substring(0, MAXIMUM_SEGMENT_LENGTH);
    }

    private String single(ParsedDocument document) {
        return String.join("\n\n", document.pages());
    }

    private String baseType(String mediaType) {
        if (mediaType == null) {
            return "";
        }
        var separator = mediaType.indexOf(';');
        return (separator < 0 ? mediaType : mediaType.substring(0, separator)).trim().toLowerCase();
    }
}
