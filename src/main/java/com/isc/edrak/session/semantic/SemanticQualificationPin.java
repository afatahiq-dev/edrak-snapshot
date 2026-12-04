package com.isc.edrak.session.semantic;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * The lock on Phase 2. A deployment may set
 * {@code edrak.session.semantic.qualification-pin} to the SHA-256 of a
 * <em>signed</em> WP3 qualification contract; the evaluator is constructed
 * only if the contract on the classpath is agreed, carries both signatures,
 * and hashes to that pin. The contract shipped today is an unsigned draft,
 * so no value of the property starts an evaluator — the same discipline as
 * the C1 candidates, whose property production never sets before selection.
 *
 * <p><strong>Which evaluator qualified is the selection's, not the
 * pin's.</strong> The pin binds the thresholds contract, not the evaluator
 * identity ({@code provider:model@prompt hash}) that met them: as with C1
 * (ADR-034, step 2.1, "no model is selected at 2.1"), the thresholds are
 * signed <em>before</em> any candidate is run, so the contract cannot name the
 * evaluator that later passes them. The identity is recorded by the selection
 * that follows the qualification run, beside the pin — as
 * {@code edrak.ingestion.extractor.selected-by} is for C1:
 * {@code edrak.session.semantic.selected-identity} (the qualified identity)
 * and {@code edrak.session.semantic.selected-by} (the W3 verdict the
 * selection rests on). {@link SemanticEvaluatorConfiguration} requires both
 * whenever the pin is set and refuses to start unless the constructed
 * evaluator's {@link LlmSemanticEvaluator#identity()} equals the selected one
 * exactly.
 */
public final class SemanticQualificationPin {

    public static final String CONTRACT_RESOURCE = "/evaluation/w3-thresholds.json";

    public record Verdict(boolean admitted, String sha256, List<String> refusals) {
    }

    private SemanticQualificationPin() {
    }

    public static Verdict verify(String pin) {
        try (var stream = SemanticQualificationPin.class.getResourceAsStream(CONTRACT_RESOURCE)) {
            if (stream == null) {
                return new Verdict(false, "", List.of("no qualification contract at " + CONTRACT_RESOURCE));
            }
            return verify(pin, stream.readAllBytes());
        } catch (IOException e) {
            return new Verdict(false, "", List.of("qualification contract unreadable: " + e.getMessage()));
        }
    }

    public static Verdict verify(String pin, byte[] contract) {
        var refusals = new ArrayList<String>();
        var sha256 = sha256(contract);
        JsonNode json;
        try {
            json = new ObjectMapper().readTree(contract);
        } catch (RuntimeException notJson) {
            return new Verdict(false, sha256, List.of("qualification contract is not JSON"));
        }
        if (!json.path("agreed").asBoolean(false)) {
            refusals.add("contract not agreed (agreed is not true)");
        }
        var signatures = json.path("authority").path("signatures");
        for (var signer : List.of("architecture", "knowledgeEngineering")) {
            var signature = signatures.path(signer);
            if (signature.isMissingNode() || signature.isNull() || signature.asText("").isBlank()) {
                refusals.add("missing signature: " + signer);
            }
        }
        if (pin == null || pin.isBlank()) {
            refusals.add("no qualification pin");
        } else if (!pin.strip().equalsIgnoreCase(sha256)) {
            refusals.add("qualification pin does not match the contract (" + sha256 + ")");
        }
        return new Verdict(refusals.isEmpty(), sha256, List.copyOf(refusals));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
