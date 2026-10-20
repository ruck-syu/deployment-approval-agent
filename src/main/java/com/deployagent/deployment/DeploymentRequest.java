package com.deployagent.deployment;

import com.deployagent.context.ContextSnapshot;
import java.time.Instant;
import java.util.UUID;

public record DeploymentRequest(
        UUID id,
        String service,
        Environment environment,
        String commitRef,
        String requestedBy,
        Instant scheduledFor,
        DeploymentStatus status,
        String traceId,
        ContextSnapshot context,
        int version,
        Instant createdAt,
        Instant updatedAt) {
}
