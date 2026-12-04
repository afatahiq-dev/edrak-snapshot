package com.isc.edrak.api;

import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.semantic.SemanticSearchService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Semantic candidate search (specification section 9.4).
 *
 * <p>Not the Recall Engine of section 11 — there is no ranking model, lexical
 * merge, graph expansion or conflict detection here. This returns canonical
 * identifiers that a natural-language query surfaced, each resolved and
 * governance-checked against PostgreSQL, which is the M3 definition of done and
 * the input the M4 recall engine will consume.
 */
@RestController
@RequestMapping("/api/v1/semantic")
public class SemanticSearchController {

    private final SemanticSearchService searchService;
    private final CallerIdentityResolver callerResolver;

    public SemanticSearchController(SemanticSearchService searchService,
                                    CallerIdentityResolver callerResolver) {
        this.searchService = searchService;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/search")
    public List<SemanticSearchService.SemanticResult> search(
            @RequestParam("q") String query,
            @RequestParam(value = "domain", required = false) List<String> domains,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return searchService.search(query, domains, limit, callerResolver.current());
    }
}
