package com.deployagent.assessment;

import java.time.Instant;
import java.util.UUID;

public record StoredAssessment(long id, UUID deploymentId, RiskAssessment assessment, String humanQuestion,
        Instant createdAt) {
}
