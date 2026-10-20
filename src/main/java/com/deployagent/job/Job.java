package com.deployagent.job;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

public record Job(
        long id,
        JobType type,
        UUID deploymentId,
        JsonNode payload,
        JobStatus status,
        int attempts,
        int maxAttempts,
        Instant runAt) {
}
