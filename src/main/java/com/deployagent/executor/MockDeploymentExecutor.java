package com.deployagent.executor;

import com.deployagent.deployment.DeploymentRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Demo-mode executor: never deploys anything. A commit ref containing "fail-deploy" simulates a failed rollout. */
@Component
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true", matchIfMissing = true)
public class MockDeploymentExecutor implements DeploymentExecutor {

    @Override
    public ExecutionResult execute(DeploymentRequest deployment) {
        if (deployment.commitRef().contains("fail-deploy")) {
            return new ExecutionResult(false, "Simulated rollout failure (demo mode)");
        }
        return new ExecutionResult(true, "Simulated rollout of " + deployment.service() + "@"
                + deployment.commitRef() + " to " + deployment.environment() + " (demo mode, nothing was deployed)");
    }
}
