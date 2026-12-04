package com.isc.edrak.observability;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param correlationHeader inbound header carrying the Hub's correlation ID
 */
@ConfigurationProperties(prefix = "edrak.observability")
public record ObservabilityProperties(String correlationHeader) {

    public ObservabilityProperties {
        correlationHeader = correlationHeader == null || correlationHeader.isBlank()
                ? "X-Correlation-Id"
                : correlationHeader;
    }
}
