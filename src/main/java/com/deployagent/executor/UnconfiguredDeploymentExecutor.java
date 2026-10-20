package com.deployagent.executor;

import com.deployagent.deployment.DeploymentRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Used when demo mode is off. This project ships no real rollout integration, so an approved deployment ends in
 * FAILED with a clear message instead of the app refusing to start or pretending something was deployed.
 */
@Component
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "false")
public class UnconfiguredDeploymentExecutor implements DeploymentExecutor {

    @Override
    public ExecutionResult execute(DeploymentRequest deployment) {
        return new ExecutionResult(false,
                "No deployment executor is configured; implement DeploymentExecutor for your platform");
    }
}
