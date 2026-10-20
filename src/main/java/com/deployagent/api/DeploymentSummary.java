package com.deployagent.api;

import com.deployagent.assessment.RiskLevel;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.PolicyOutcome;
import java.time.Instant;
import java.util.UUID;

/** One row of the list view; risk and outcome come from the latest assessment and policy decision, if any. */
public record DeploymentSummary(
        UUID id,
        String service,
        Environment environment,
        String commitRef,
        String requestedBy,
        DeploymentStatus status,
        Double riskScore,
        RiskLevel riskLevel,
        PolicyOutcome policyOutcome,
        Instant scheduledFor,
        Instant createdAt,
        Instant updatedAt) {
}
