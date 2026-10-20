package com.deployagent.context;

import com.deployagent.deployment.DeploymentRequest;

/** Context tool: CI results for the deployment's commit. */
public interface TestResultsTool {

    TestResults getTestResults(DeploymentRequest deployment);
}
