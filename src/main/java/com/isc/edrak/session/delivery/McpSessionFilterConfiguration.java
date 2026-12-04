package com.isc.edrak.session.delivery;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Mounts {@link McpSessionFilter} on the MCP endpoint, and only there. After
 * Spring Security, so a request it refuses never reaches the registry; the
 * order does not otherwise matter, because every wrapper in the chain writes
 * through to the one this filter puts on a listening GET.
 */
@Configuration(proxyBeanMethods = false)
public class McpSessionFilterConfiguration {

    @Bean
    FilterRegistrationBean<McpSessionFilter> mcpSessionFilter(McpSessionRegistry registry,
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        var registration = new FilterRegistrationBean<>(new McpSessionFilter(registry));
        registration.addUrlPatterns(endpoint);
        registration.setOrder(Ordered.LOWEST_PRECEDENCE - 10);
        return registration;
    }
}
