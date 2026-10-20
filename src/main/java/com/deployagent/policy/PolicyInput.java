package com.deployagent.policy;

import com.deployagent.assessment.RiskAssessment;
import com.deployagent.assessment.RiskLevel;
import com.deployagent.context.ContextSnapshot;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.Environment;
import java.time.Instant;

/**
 * What the rules are allowed to see. Deterministic facts (environment, tier, tests, schedule) come from
 * the deployment and its tool-gathered context, never from the model; only score, level and confidence
 * come from the advisory assessment.
 *
 * @param humanAlreadyInvolved an approver has already looked at this deployment (e.g. asked a question)
 */
public record PolicyInput(
        Environment environment,
        int serviceTier,
        TestResults tests,
        double riskScore,
        RiskLevel riskLevel,
        double confidence,
        Instant scheduledFor,
        boolean humanAlreadyInvolved) {

    public static PolicyInput of(DeploymentRequest deployment, ContextSnapshot context, RiskAssessment assessment,
            boolean humanAlreadyInvolved) {
        return new PolicyInput(
                deployment.environment(),
                context.serviceInfo().tier(),
                context.tests(),
                assessment.riskScore(),
                assessment.level(),
                assessment.confidence(),
                deployment.scheduledFor(),
                humanAlreadyInvolved);
    }
}
