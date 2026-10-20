package com.deployagent.approval;

import java.time.Instant;
import java.util.UUID;

public record ApprovalTask(
        long id,
        UUID deploymentId,
        long policyDecisionId,
        String assignee,
        int escalationLevel,
        ApprovalTaskStatus status,
        Instant dueAt,
        String decidedBy,
        String decisionComment,
        Instant decidedAt,
        Instant createdAt) {
}
