package com.isc.edrak.api.dto;

import jakarta.validation.constraints.NotBlank;

/** Manual authority routing (section 8.3). */
public record AssignOwnerRequest(@NotBlank String ownerFunction) {
}
