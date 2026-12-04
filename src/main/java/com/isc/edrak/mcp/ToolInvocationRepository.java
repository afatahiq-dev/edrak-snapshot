package com.isc.edrak.mcp;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ToolInvocationRepository extends JpaRepository<ToolInvocation, UUID> {

    Optional<ToolInvocation> findByCallerSubjectAndToolNameAndRequestId(
            String callerSubject, String toolName, String requestId);
}
