package com.deployagent.context;

import com.deployagent.deployment.DeploymentRequest;

/**
 * Context tool: what the deployment changes. The Java tools take the request rather than its id so
 * implementations don't re-read the row; the LLM-facing tool is still {@code getDiff(deploymentId)}.
 */
public interface DiffTool {

    DiffSummary getDiff(DeploymentRequest deployment);
}
