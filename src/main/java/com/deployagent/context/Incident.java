package com.deployagent.context;

import java.time.Instant;

/** @param severity SEV1 (worst) to SEV4 */
public record Incident(String id, String severity, String title, Instant occurredAt) {

    public boolean isSev1() {
        return "SEV1".equals(severity);
    }
}
