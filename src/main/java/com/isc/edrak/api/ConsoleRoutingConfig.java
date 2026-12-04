package com.isc.edrak.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serves the ingestion console at {@code /console/} rather than only at
 * {@code /console/index.html}.
 *
 * <p>Spring Boot resolves a welcome page for the application root and not for a
 * sub-path, so without this the directory URL — the one anybody actually types
 * or bookmarks — returns 404 while the file beside it returns 200. A confusing
 * result to debug, and entirely avoidable.
 *
 * <p>The directory URL is forwarded (the browser keeps it, and the request is
 * served by the static handler under the console's own security chain); the
 * slash-less form is redirected to it, because a forward would leave the
 * browser resolving relative assets against the wrong base. Conditional on the same property, so a deployment with the
 * console off has neither the assets nor a route to them.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.console", name = "enabled", havingValue = "true")
public class ConsoleRoutingConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        // Without the trailing slash the browser's base URL is /console, and every
        // relative asset (console.css, chat.js …) resolves one level too high, to
        // /console.css. So /console is redirected, not forwarded: the address bar
        // gains the slash, the base becomes the directory, and the sign-in
        // redirect_uri is one URL, always.
        registry.addRedirectViewController("/console", "/console/");
        registry.addViewController("/console/").setViewName("forward:/console/index.html");
    }
}
