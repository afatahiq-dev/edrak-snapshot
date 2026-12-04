package com.isc.edrak.security;

import com.isc.edrak.observability.ObservabilityProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * Which other origins may call the API from a browser: a console hosted
 * somewhere other than EdrakQi itself.
 *
 * <p>Empty by default, and empty means no CORS at all, exactly as before this
 * existed: a browser on another origin is refused by its own same-origin rule,
 * and nothing here answers it. Set {@code edrak.console.allowed-origins} to a
 * comma-separated list of exact origins ({@code https://console.isc.example})
 * and the API, its event streams included, answers those and only those.
 *
 * <p>Bearer CORS, never credentialed. The console sends its token in the
 * {@code Authorization} header; there is no cookie for a foreign page to ride
 * on, so {@code Access-Control-Allow-Credentials} stays off and a page on an
 * allowed origin can do nothing its own token could not already do. The
 * methods are the ones the API uses and no more; the headers are the token,
 * the body's type, the correlation id, and {@code Last-Event-ID} for a stream
 * that resumes. The correlation id is exposed so a hosted console can quote it
 * when it reports a failure.
 *
 * <p>Deliberately not a {@link UrlBasedCorsConfigurationSource} bean: Spring
 * Security applies such a bean to every filter chain it finds, and this is for
 * the API chain alone. {@link SecurityConfig} hands it to that chain.
 */
@Component
public class ConsoleCors {

    static final List<String> METHODS = List.of("GET", "POST", "PUT", "DELETE");

    private final List<String> origins;
    private final String correlationHeader;

    public ConsoleCors(@Value("${edrak.console.allowed-origins:}") String allowedOrigins,
                       ObservabilityProperties observability) {
        this.origins = allowedOrigins == null ? List.of() : Arrays.stream(allowedOrigins.split(","))
                .map(String::strip)
                .filter(origin -> !origin.isEmpty())
                // An origin has no path; a pasted trailing slash would never match.
                .map(origin -> origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin)
                .toList();
        this.correlationHeader = observability.correlationHeader();
    }

    /** Whether any origin was named. When not, the API chain answers no CORS at all. */
    public boolean enabled() {
        return !origins.isEmpty();
    }

    public List<String> origins() {
        return origins;
    }

    /** The policy for {@code /api/**}; nothing else is registered, so nothing else answers. */
    public CorsConfigurationSource source() {
        var policy = new CorsConfiguration();
        policy.setAllowedOrigins(origins);
        policy.setAllowedMethods(METHODS);
        policy.setAllowedHeaders(List.of("Authorization", "Content-Type", correlationHeader, "Last-Event-ID"));
        policy.setExposedHeaders(List.of(correlationHeader));
        policy.setAllowCredentials(false);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", policy);
        return source;
    }
}
