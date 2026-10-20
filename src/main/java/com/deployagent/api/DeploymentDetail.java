package com.deployagent.api;

import com.deployagent.approval.ApprovalTask;
import com.deployagent.assessment.StoredAssessment;
import com.deployagent.audit.AuditEvent;
import com.deployagent.context.ContextSnapshot;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.StoredPolicyDecision;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Everything about one deployment. Lists are oldest first, so the last assessment and policy decision
 * are the current ones and earlier entries show earlier "request more info" rounds.
 *
 * @param pendingApproval the open approval task, present only while the deployment is AWAITING_APPROVAL
 */
public record DeploymentDetail(
        UUID id,
        String service,
        Environment environment,
        String commitRef,
        String requestedBy,
        Instant scheduledFor,
        DeploymentStatus status,
        String traceId,
        Instant createdAt,
        Instant updatedAt,
        ContextSnapshot context,
        List<StoredAssessment> assessments,
        List<StoredPolicyDecision> policyDecisions,
        List<ApprovalTask> approvalTasks,
        ApprovalTask pendingApproval,
        List<AuditEvent> auditTrail) {
}
