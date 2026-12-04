package com.isc.edrak.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param localJwt local development JWT settings; never enabled in production.
 */
@ConfigurationProperties(prefix = "edrak.security")
public record EdrakSecurityProperties(LocalJwt localJwt) {

    public EdrakSecurityProperties {
        if (localJwt == null) {
            localJwt = new LocalJwt(false, null);
        }
    }

    public record LocalJwt(boolean enabled, String secret) {
    }
}
