package com.deployagent.approval;

/** The deployment is not waiting for a human (never was, or someone/something else decided first). */
public class DecisionConflictException extends RuntimeException {

    public DecisionConflictException(String message) {
        super(message);
    }
}
