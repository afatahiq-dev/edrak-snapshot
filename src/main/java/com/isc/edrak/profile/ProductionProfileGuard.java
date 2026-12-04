package com.isc.edrak.profile;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;

/**
 * Refuses to start a deployment whose configuration contradicts its declared
 * production profile (ARP-001 v1.2 §0.1). The profile is a promise; this is
 * where the promise is checked before the first request.
 *
 * <ul>
 *   <li><b>P1</b> — no comprehension candidate, no semantic pin: document
 *   ingestion and semantic interventions are disabled by the profile, so a
 *   configuration that tries to enable them is a mistake, not an override.</li>
 *   <li><b>P2</b> — a comprehension candidate <em>and</em> Architecture's
 *   selection reference (the C1 verdict it rests on) are both required;
 *   the semantic pin stays optional and keeps its own lock.</li>
 *   <li><b>P3</b> — refused: Phase 3 is not built.</li>
 *   <li><b>DEVELOPMENT</b> — no constraint; logged, so nobody mistakes it for production.</li>
 * </ul>
 *
 * <p>Every production profile also refuses the two settings that change who
 * may make something true: the development token decoder, and an agent write
 * mode other than {@code PROPOSE_ONLY}.
 */
@Configuration(proxyBeanMethods = false)
public class ProductionProfileGuard {

    private static final Logger log = LoggerFactory.getLogger(ProductionProfileGuard.class);

    private final String profile;
    private final String candidate;
    private final String selectedBy;
    private final String semanticPin;
    private final String flywayLocations;
    private final boolean localJwtEnabled;
    private final String agentWriteMode;

    public ProductionProfileGuard(@Value("${edrak.production-profile:}") String profile,
                                  @Value("${edrak.ingestion.extractor.candidate:}") String candidate,
                                  @Value("${edrak.ingestion.extractor.selected-by:}") String selectedBy,
                                  @Value("${edrak.session.semantic.qualification-pin:}") String semanticPin,
                                  @Value("${spring.flyway.locations:classpath:db/migration}") String flywayLocations,
                                  @Value("${edrak.security.local-jwt.enabled:false}") boolean localJwtEnabled,
                                  @Value("${edrak.governance.agent-write-mode:PROPOSE_ONLY}") String agentWriteMode,
                                  org.springframework.core.env.Environment environment) {
        // A test declares the production profile on purpose, to exercise what
        // production refuses, and loads the fixtures it needs to do so. The
        // seed check is about a deployment, so it asks whether this is one —
        // from the environment, because a profile set by @ActiveProfiles never
        // reaches the spring.profiles.active property.
        var underTest = java.util.Arrays.asList(environment.getActiveProfiles()).contains("test");
        this.flywayLocations = underTest ? "classpath:db/migration" : flywayLocations;
        // Same reasoning: the suite signs its own tokens so it can drive the
        // real resource-server path, including under a production profile.
        this.localJwtEnabled = !underTest && localJwtEnabled;
        this.agentWriteMode = agentWriteMode;
        this.profile = profile;
        this.candidate = candidate;
        this.selectedBy = selectedBy;
        this.semanticPin = semanticPin;
    }

    @PostConstruct
    void verify() {
        var p = ProductionProfile.parse(profile);
        var refusals = check(p, candidate, selectedBy, semanticPin, flywayLocations, localJwtEnabled, agentWriteMode);
        if (!refusals.isEmpty()) {
            throw new IllegalStateException("Production profile " + p.name() + " refuses this configuration: "
                    + String.join("; ", refusals) + " (ARP-001 v1.2 §0.1).");
        }
        if (p.isProduction()) {
            log.info("Production profile {}: document ingestion {}, semantic interventions under the §6.3 gate, capability negotiation disabled.",
                    p.name(), p == ProductionProfile.P1_CONVERSATIONAL_INSTITUTIONAL_COGNITION ? "disabled" : "through the selected candidate");
        } else {
            log.info("No production profile declared (development): every faculty follows its own configuration.");
        }
    }

    static List<String> check(ProductionProfile p, String candidate, String selectedBy, String semanticPin) {
        return check(p, candidate, selectedBy, semanticPin, "classpath:db/migration");
    }

    static List<String> check(ProductionProfile p, String candidate, String selectedBy, String semanticPin,
                              String flywayLocations) {
        return check(p, candidate, selectedBy, semanticPin, flywayLocations, false, "PROPOSE_ONLY");
    }

    static List<String> check(ProductionProfile p, String candidate, String selectedBy, String semanticPin,
                              String flywayLocations, boolean localJwtEnabled, String agentWriteMode) {
        var refusals = new ArrayList<String>();
        // The development decoder is not an extra way in beside the issuer. It
        // replaces it: SecurityConfig declares it as the JwtDecoder bean, and
        // Boot's own resource-server decoder backs off when one exists. Turned
        // on, every token signed with one shared 32-byte secret is believed,
        // with whatever function, clearance and scope it claims. It also
        // re-opens agent-key minting, which is refused under an issuer by
        // design.
        if (p.isProduction() && localJwtEnabled) {
            refusals.add("the development token decoder is enabled (edrak.security.local-jwt.enabled) — it replaces "
                    + "the enterprise issuer, so whoever holds its shared secret decides every caller's authority");
        }
        // Section 2: an AI proposal is not enterprise truth. The mode has a
        // second legal value, and every confirm path that bars an agent reads
        // this one property. Spring binds it relaxed, so compare the same way.
        var mode = agentWriteMode == null ? "" : agentWriteMode.strip().replace('-', '_').toUpperCase(java.util.Locale.ROOT);
        if (p.isProduction() && !mode.isEmpty() && !mode.equals("PROPOSE_ONLY")) {
            refusals.add("agents may only propose in production, but edrak.governance.agent-write-mode="
                    + agentWriteMode.strip() + " would let an agent holding edrak.validate confirm");
        }
        // The seeds are a fictional enterprise: eight confirmed outcome states,
        // a confirmed assembly, validation records attributed to a named
        // compliance officer. They are safe in development and in tests because
        // production loads db/migration alone — which is a fact about one line
        // of configuration, not a property of the system. Run them in
        // production and ISC's register would hold confirmed enterprise
        // vocabulary nobody in the enterprise decided, signed by somebody who
        // does not work there. So the instance refuses to start instead.
        if (p.isProduction() && flywayLocations != null && flywayLocations.contains("db/seed")) {
            refusals.add("the fixture seeds (db/seed) are in spring.flyway.locations — they confirm "
                    + "experiences, outcomes and validations that no one in this enterprise decided");
        }
        var hasCandidate = candidate != null && !candidate.isBlank();
        var hasSelection = selectedBy != null && !selectedBy.isBlank();
        var hasPin = semanticPin != null && !semanticPin.isBlank();
        switch (p) {
            case DEVELOPMENT -> { }
            case P1_CONVERSATIONAL_INSTITUTIONAL_COGNITION -> {
                if (hasCandidate) {
                    refusals.add("document ingestion is disabled in P1 but a comprehension candidate is configured (edrak.ingestion.extractor.candidate=" + candidate.strip() + ")");
                }
                if (hasPin) {
                    refusals.add("semantic interventions are disabled in P1 but a qualification pin is configured (edrak.session.semantic.qualification-pin)");
                }
            }
            case P2_SEMANTIC_INSTITUTIONAL_COGNITION -> {
                if (!hasCandidate) {
                    refusals.add("P2 requires a comprehension candidate selected after C1 (edrak.ingestion.extractor.candidate)");
                }
                if (!hasSelection) {
                    refusals.add("P2 requires Architecture's selection reference (edrak.ingestion.extractor.selected-by, the C1 verdict the selection rests on)");
                }
            }
            case P3_EXPERIENCE_FACTORY_COGNITION ->
                    refusals.add("P3 cannot be selected: Phase 3 (capability-agent relationships, WP6/WP7) is not built; it begins when the Agent Hub provides one real Capability Agent (R7)");
        }
        return refusals;
    }
}
