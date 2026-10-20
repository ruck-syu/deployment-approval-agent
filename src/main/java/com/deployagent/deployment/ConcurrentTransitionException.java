package com.deployagent.deployment;

import java.util.UUID;

/** Thrown when the row was no longer in the expected status: someone else moved it first. */
public class ConcurrentTransitionException extends RuntimeException {

    public ConcurrentTransitionException(UUID id, DeploymentStatus expected, DeploymentStatus target) {
        super("Deployment " + id + " was not in " + expected + " when moving to " + target);
    }
}
