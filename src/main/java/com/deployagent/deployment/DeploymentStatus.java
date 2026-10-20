package com.deployagent.deployment;

public enum DeploymentStatus {
    RECEIVED,
    GATHERING_CONTEXT,
    ASSESSING,
    AWAITING_APPROVAL,
    APPROVED,
    REJECTED,
    DEPLOYING,
    DONE,
    FAILED;

    public boolean isTerminal() {
        return this == REJECTED || this == DONE || this == FAILED;
    }
}
