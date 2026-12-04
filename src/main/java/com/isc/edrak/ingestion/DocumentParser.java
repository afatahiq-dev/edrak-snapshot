package com.isc.edrak.ingestion;

/**
 * Turns an uploaded original into text (specification section 8, stage
 * "Extract text/structure").
 *
 * <p>A port: which library reads a PDF is an infrastructure decision, and the
 * pipeline must not depend on it. Implementations receive untrusted bytes
 * (section 17) and must not execute anything they find in them.
 */
public interface DocumentParser {

    /** @return true when this parser handles the given media type */
    boolean supports(String mediaType);

    /**
     * @param content  the original bytes
     * @param mediaType detected media type
     * @param filename original filename, used only for diagnostics
     */
    ParsedDocument parse(byte[] content, String mediaType, String filename);
}
