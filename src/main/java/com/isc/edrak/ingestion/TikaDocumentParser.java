package com.isc.edrak.ingestion;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.microsoft.OfficeParser;
import org.apache.tika.parser.microsoft.ooxml.OOXMLParser;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.sax.ToXMLContentHandler;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses binary document formats with Apache Tika.
 *
 * <p>Only PDF and the Microsoft Office formats route here; plain text, Markdown,
 * CSV and JSON are read directly by {@link PlainTextDocumentParser}. That is
 * deliberate: an uploaded document is untrusted input (section 17), and every
 * parser on the classpath is attack surface, so Edrak carries the two parser
 * modules it needs rather than Tika's standard aggregate.
 *
 * <p>Since SEC-PARSER-001 the parser set is also named here rather than
 * discovered: exactly {@link PDFParser}, {@link OOXMLParser} and
 * {@link OfficeParser}, handed to {@link AutoDetectParser} explicitly. Service
 * discovery would pick up whatever parser a future dependency happened to put
 * on the classpath, which is the drift the finding was about; naming the set
 * makes the classpath a second control rather than the only one.
 *
 * <p>Tika's XHTML output is used rather than plain text because it marks page
 * boundaries. Page numbers are the locator a reviewer of a PDF policy actually
 * needs (section 7), and they are lost in a flat text extraction.
 */
@Component
public class TikaDocumentParser implements DocumentParser {

    static final String PARSER_NAME = "apache-tika";
    static final String PARSER_VERSION = "4.0.0";

    private static final Set<String> SUPPORTED = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/msword",
            "application/vnd.ms-excel");

    /** The parsers Edrak accepts, and no other. Package-private so the guard test can read it. */
    static final List<Class<? extends Parser>> PARSERS =
            List.of(PDFParser.class, OOXMLParser.class, OfficeParser.class);

    private static final Pattern PAGE_DIV =
            Pattern.compile("<div\\s+class=\"page\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    /** Tika writes paragraphs as <p>; keep those breaks when stripping markup. */
    private static final Pattern BLOCK_END =
            Pattern.compile("</(p|h1|h2|h3|h4|h5|h6|li|div|tr)>", Pattern.CASE_INSENSITIVE);

    @Override
    public boolean supports(String mediaType) {
        return mediaType != null && SUPPORTED.contains(baseType(mediaType));
    }

    @Override
    public ParsedDocument parse(byte[] content, String mediaType, String filename) {
        var handler = new ToXMLContentHandler();
        var metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, mediaType);
        try (var stream = TikaInputStream.get(content, metadata)) {
            var context = new ParseContext();
            // The parser set is explicit, not discovered: a format outside it
            // yields no text rather than reaching an unexpected parser, and a
            // parser that arrives on the classpath uninvited is never used.
            new AutoDetectParser(parsers()).parse(stream, handler, metadata, context);
        } catch (Exception exception) {
            throw new DocumentParseException(
                    "Could not parse %s as %s.".formatted(filename, mediaType), exception);
        }
        var xhtml = handler.toString();
        return new ParsedDocument(mediaType, splitPages(xhtml), PARSER_NAME, PARSER_VERSION);
    }

    /**
     * Splits Tika's XHTML on page divs. Formats without pages produce a single
     * block, which the segmenter then divides by paragraph.
     */
    private List<String> splitPages(String xhtml) {
        var matcher = PAGE_DIV.matcher(xhtml);
        var starts = new ArrayList<Integer>();
        while (matcher.find()) {
            starts.add(matcher.end());
        }
        if (starts.isEmpty()) {
            var body = stripMarkup(xhtml);
            return body.isBlank() ? List.of() : List.of(body);
        }
        var pages = new ArrayList<String>(starts.size());
        for (var index = 0; index < starts.size(); index++) {
            var end = index + 1 < starts.size() ? starts.get(index + 1) : xhtml.length();
            pages.add(stripMarkup(xhtml.substring(starts.get(index), end)));
        }
        return pages;
    }

    private String stripMarkup(String markup) {
        var withBreaks = BLOCK_END.matcher(markup).replaceAll("\n\n");
        var stripped = TAG.matcher(withBreaks).replaceAll("");
        return unescape(stripped).replaceAll("\n{3,}", "\n\n").trim();
    }

    private String unescape(String text) {
        return text.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ");
    }

    private static Parser[] parsers() {
        return new Parser[] {new PDFParser(), new OOXMLParser(), new OfficeParser()};
    }

    private String baseType(String mediaType) {
        var separator = mediaType.indexOf(';');
        return (separator < 0 ? mediaType : mediaType.substring(0, separator)).trim().toLowerCase();
    }
}
