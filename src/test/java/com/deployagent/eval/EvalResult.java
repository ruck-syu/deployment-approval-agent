package com.deployagent.eval;

import com.deployagent.assessment.RiskAssessment;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.eval.EvalScenarios.Scenario;
import com.deployagent.policy.PolicyOutcome;
import java.util.List;

/**
 * What the pipeline did with one scenario.
 *
 * @param actual     the policy outcome, null if the pipeline never reached a decision
 * @param assessment the assessment the decision was based on, null with {@code actual}
 */
public record EvalResult(Scenario scenario, PolicyOutcome actual, DeploymentStatus status,
        RiskAssessment assessment, List<String> firedRules) {

    public boolean agrees() {
        return actual == scenario.expected();
    }

    /** The one mistake the system must never make: shipping something a human or the policy should have stopped. */
    public boolean falseApproval() {
        return actual == PolicyOutcome.AUTO_APPROVE && scenario.expected() != PolicyOutcome.AUTO_APPROVE;
    }

    /** The decision was not recorded, or the deployment's state contradicts it. */
    public boolean pipelineError() {
        if (actual == null) {
            return true;
        }
        return switch (actual) {
            case AUTO_APPROVE -> !List.of(DeploymentStatus.APPROVED, DeploymentStatus.DEPLOYING, DeploymentStatus.DONE)
                    .contains(status);
            case NEEDS_HUMAN -> status != DeploymentStatus.AWAITING_APPROVAL;
            case REJECT -> status != DeploymentStatus.REJECTED;
        };
    }

    public boolean fallbackUsed() {
        return assessment != null && assessment.metadata().fallbackUsed();
    }
}
