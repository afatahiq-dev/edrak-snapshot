package com.isc.edrak.api.dto;

import com.isc.edrak.recall.RecallQuery;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;
import java.util.List;

/**
 * A recall request.
 *
 * @param question           what the caller wants to know
 * @param domains            optional restriction; narrows what is searched
 * @param asOf               answer as the corpus stood on this date
 * @param includeSuperseded  explicit intent to see history as well as current
 *                           truth (section 6.2)
 * @param limit              maximum grounded objects
 */
public record RecallRequest(
        @NotBlank String question,
        List<String> domains,
        LocalDate asOf,
        Boolean includeSuperseded,
        @Min(1) @Max(50) Integer limit) {

    /*
     * includeSuperseded is a Boolean, not a boolean. Jackson maps an omitted
     * field to null, and null cannot be mapped onto a primitive - so declaring
     * it primitive would make an optional flag mandatory in practice, rejecting
     * every request that did not mention it.
     */
    public RecallRequest {
        includeSuperseded = includeSuperseded != null && includeSuperseded;
    }

    public RecallQuery toQuery() {
        return new RecallQuery(question, domains, asOf, includeSuperseded, limit);
    }
}
