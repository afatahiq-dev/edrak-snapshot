package com.isc.edrak.ecosystem;

import java.util.UUID;

public class McpEndpointNotFoundException extends RuntimeException {
    public McpEndpointNotFoundException(UUID id) {
        super("No MCP registered with id " + id);
    }
}
