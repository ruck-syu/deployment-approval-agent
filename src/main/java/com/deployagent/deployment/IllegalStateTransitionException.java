package com.deployagent.deployment;

public class IllegalStateTransitionException extends RuntimeException {

    private final DeploymentStatus from;
    private final DeploymentStatus to;

    public IllegalStateTransitionException(DeploymentStatus from, DeploymentStatus to) {
        super("Illegal deployment transition " + from + " -> " + to);
        this.from = from;
        this.to = to;
    }

    public DeploymentStatus from() {
        return from;
    }

    public DeploymentStatus to() {
        return to;
    }
}
