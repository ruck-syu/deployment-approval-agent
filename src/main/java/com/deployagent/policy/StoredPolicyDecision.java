package com.deployagent.policy;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record StoredPolicyDecision(long id, UUID deploymentId, long assessmentId, PolicyOutcome outcome,
        List<FiredRule> firedRules, JsonNode policyConfig, Instant createdAt) {
}
