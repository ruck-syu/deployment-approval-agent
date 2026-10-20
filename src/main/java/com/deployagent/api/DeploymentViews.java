package com.deployagent.api;

import com.deployagent.approval.ApprovalTask;
import com.deployagent.approval.ApprovalTaskRepository;
import com.deployagent.approval.ApprovalTaskStatus;
import com.deployagent.assessment.AssessmentRepository;
import com.deployagent.assessment.RiskLevel;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentNotFoundException;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.PolicyDecisionRepository;
import com.deployagent.policy.PolicyOutcome;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Read-side assembly of API views from the individual tables. */
@Component
public class DeploymentViews {

    private final JdbcClient jdbc;
    private final DeploymentRepository deployments;
    private final AssessmentRepository assessments;
    private final PolicyDecisionRepository policyDecisions;
    private final ApprovalTaskRepository approvalTasks;
    private final AuditLog audit;

    public DeploymentViews(JdbcClient jdbc, DeploymentRepository deployments, AssessmentRepository assessments,
            PolicyDecisionRepository policyDecisions, ApprovalTaskRepository approvalTasks, AuditLog audit) {
        this.jdbc = jdbc;
        this.deployments = deployments;
        this.assessments = assessments;
        this.policyDecisions = policyDecisions;
        this.approvalTasks = approvalTasks;
        this.audit = audit;
    }

    /** One query with LATERAL joins for the latest assessment and decision, instead of N+1 lookups. */
    public List<DeploymentSummary> list(DeploymentStatus status, int limit) {
        return jdbc.sql("""
                SELECT d.id, d.service, d.environment, d.commit_ref, d.requested_by, d.status, d.scheduled_for,
                       d.created_at, d.updated_at, a.risk_score, a.level, p.outcome
                FROM deployment_request d
                LEFT JOIN LATERAL (SELECT risk_score, level FROM assessment
                                   WHERE deployment_id = d.id ORDER BY id DESC LIMIT 1) a ON true
                LEFT JOIN LATERAL (SELECT outcome FROM policy_decision
                                   WHERE deployment_id = d.id ORDER BY id DESC LIMIT 1) p ON true
                WHERE CAST(:status AS varchar) IS NULL OR d.status = CAST(:status AS varchar)
                ORDER BY d.created_at DESC
                LIMIT :limit
                """)
                .param("status", status == null ? null : status.name())
                .param("limit", limit)
                .query((rs, n) -> {
                    BigDecimal score = rs.getBigDecimal("risk_score");
                    String level = rs.getString("level");
                    String outcome = rs.getString("outcome");
                    return new DeploymentSummary(
                            rs.getObject("id", UUID.class),
                            rs.getString("service"),
                            Environment.valueOf(rs.getString("environment")),
                            rs.getString("commit_ref"),
                            rs.getString("requested_by"),
                            DeploymentStatus.valueOf(rs.getString("status")),
                            score == null ? null : score.doubleValue(),
                            level == null ? null : RiskLevel.valueOf(level),
                            outcome == null ? null : PolicyOutcome.valueOf(outcome),
                            rs.getTimestamp("scheduled_for").toInstant(),
                            rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("updated_at").toInstant());
                })
                .list();
    }

    public DeploymentDetail detail(UUID id) {
        DeploymentRequest d = deployments.findById(id).orElseThrow(() -> new DeploymentNotFoundException(id));
        List<ApprovalTask> tasks = approvalTasks.findByDeployment(id);
        ApprovalTask pending = d.status() == DeploymentStatus.AWAITING_APPROVAL
                ? tasks.stream().filter(t -> t.status() == ApprovalTaskStatus.PENDING).findFirst().orElse(null)
                : null;
        return new DeploymentDetail(
                d.id(),
                d.service(),
                d.environment(),
                d.commitRef(),
                d.requestedBy(),
                d.scheduledFor(),
                d.status(),
                d.traceId(),
                d.createdAt(),
                d.updatedAt(),
                d.context(),
                assessments.findByDeployment(id),
                policyDecisions.findByDeployment(id),
                tasks,
                pending,
                audit.forDeployment(id));
    }
}
