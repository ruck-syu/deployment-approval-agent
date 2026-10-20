package com.deployagent.audit;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

public record AuditEvent(
        long id,
        UUID deploymentId,
        AuditEventType type,
        String actor,
        String traceId,
        JsonNode payload,
        Instant createdAt) {
}
