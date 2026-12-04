package com.isc.edrak.assembly;

/**
 * One thing the validator noticed about an EAL document (section 14.1).
 *
 * <p>Graded rather than uniform. An error means the assembly claims something
 * untrue and cannot be confirmed; a warning means it is honest about something
 * incomplete — a declared capability gap is the case section 14.1 exists to
 * permit, and treating it as a failure would push authors to invent
 * plausible-looking capability ids instead of admitting the gap.
 *
 * <p>{@code code} is stable and machine-readable so an agent can act on the
 * finding; {@code message} says what to do about it, because the reader is
 * usually the person who wrote the document.
 *
 * @param step the step id this concerns, or null when it is about the document
 */
public record EalFinding(String severity, String code, String step, String message) {

    private static final String ERROR = "ERROR";
    private static final String WARNING = "WARNING";

    public static EalFinding error(String code, String step, String message) {
        return new EalFinding(ERROR, code, step, message);
    }

    public static EalFinding warning(String code, String step, String message) {
        return new EalFinding(WARNING, code, step, message);
    }

    public boolean isError() {
        return ERROR.equals(severity);
    }
}
