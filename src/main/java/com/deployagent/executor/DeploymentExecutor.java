package com.deployagent.executor;

import com.deployagent.deployment.DeploymentRequest;

/**
 * Performs the actual rollout once a deployment is approved.
 * Implementations must be idempotent per deployment id: after a crash in DEPLOYING the step is retried.
 */
public interface DeploymentExecutor {

    ExecutionResult execute(DeploymentRequest deployment);

    record ExecutionResult(boolean success, String message) {
    }
}
