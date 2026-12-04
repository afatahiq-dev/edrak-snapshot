package com.isc.edrak.certification;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Certification settings (ADR-058).
 *
 * @param domain the governed area a run's scripted-expert objective is held in when the person starting the run
 *               names none ({@code EDRAK_CERTIFICATION_DOMAIN}); the person needs validate authority over it, and so
 *               does the person who signs
 */
@ConfigurationProperties(prefix = "edrak.certification")
public record CertificationProperties(String domain) {

    public CertificationProperties {
        domain = domain == null || domain.isBlank() ? null : domain.trim();
    }
}
