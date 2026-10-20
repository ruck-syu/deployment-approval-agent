package com.deployagent.deployment;

import java.util.UUID;

public class DeploymentNotFoundException extends RuntimeException {

    public DeploymentNotFoundException(UUID id) {
        super("Deployment " + id + " not found");
    }
}
