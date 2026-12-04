package com.isc.edrak.governance;

/**
 * A refusal with a code, a reason and a remedy (EOC-001 art. 13; BAIP-001 §16).
 *
 * <p>"Every refusal says what was refused, why, what to change, and who can
 * change it." The message is the why; {@link #remedy()} is what to change and
 * who can change it; {@link #code()} is the stable name an agent branches on
 * ({@code OBJECTIVE_NOT_APPROVED}, {@code EOC_NOT_ADOPTED}, ...). The status is
 * the HTTP status it leaves as. {@link #field()}, when there is one, is the
 * request field the refusal is about ({@code serviceRefs}), so an agent can
 * correct that field and not guess which of several it was (Nawaar, 22 October
 * 2026: a {@code TXP-} put into {@code serviceRefs} came back naming neither).
 */
public class RefusedException extends RuntimeException {

    private final String code;
    private final int status;
    private final String remedy;
    private final String field;

    public RefusedException(String code, int status, String reason, String remedy) {
        this(code, status, reason, remedy, null);
    }

    public RefusedException(String code, int status, String reason, String remedy, String field) {
        super(reason);
        this.code = code;
        this.status = status;
        this.remedy = remedy;
        this.field = field;
    }

    public String code() {
        return code;
    }

    public int status() {
        return status;
    }

    public String remedy() {
        return remedy;
    }

    /** The request field refused, or null when the refusal is about the request as a whole. */
    public String field() {
        return field;
    }
}
