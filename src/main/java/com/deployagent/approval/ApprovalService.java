package com.deployagent.approval;

import static com.deployagent.deployment.DeploymentStatus.*;

import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.demo.DemoProperties;
import com.deployagent.deployment.DeploymentNotFoundException;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.TransitionService;
import com.deployagent.job.JobQueue;
import com.deployagent.job.JobType;
import com.deployagent.observability.DeploymentMetrics;
import com.deployagent.observability.TraceContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Human side of the workflow: opening approval tasks, applying approver decisions, and escalating on timeout.
 * Nothing here ever approves a deployment without a human; a timeout only moves the task up the chain.
 */
@Service
public class ApprovalService {

    private final ApprovalTaskRepository tasks;
    private final DeploymentRepository deployments;
    private final TransitionService transitions;
    private final JobQueue jobQueue;
    private final AuditLog audit;
    private final DeploymentMetrics metrics;
    private final ApprovalProperties properties;
    private final DemoProperties demo;
    private final Clock clock;

    public ApprovalService(ApprovalTaskRepository tasks, DeploymentRepository deployments,
            TransitionService transitions, JobQueue jobQueue, AuditLog audit, DeploymentMetrics metrics,
            ApprovalProperties properties, DemoProperties demo, Clock clock) {
        this.tasks = tasks;
        this.deployments = deployments;
        this.transitions = transitions;
        this.jobQueue = jobQueue;
        this.audit = audit;
        this.metrics = metrics;
        this.properties = properties;
        this.demo = demo;
        this.clock = clock;
    }

    public Duration timeout() {
        return demo.enabled() ? properties.demoTimeout() : properties.timeout();
    }

    /** Questions approvers asked, oldest first. */
    public List<String> questionsFor(UUID deploymentId) {
        return tasks.findInfoRequests(deploymentId).stream().map(ApprovalTask::decisionComment).toList();
    }

    /**
     * Opens a task for a deployment that just entered AWAITING_APPROVAL. After a "request more info" round
     * the task goes back to whoever asked, at the same escalation level, rather than restarting the chain.
     * Must run in the caller's transaction so the task, its timeout job and the state change commit together.
     */
    public ApprovalTask requestApproval(DeploymentRequest d, long policyDecisionId) {
        List<ApprovalTask> infoRequests = tasks.findInfoRequests(d.id());
        int level = infoRequests.isEmpty() ? 0 : infoRequests.get(infoRequests.size() - 1).escalationLevel();
        return open(d, policyDecisionId, level);
    }

    @Transactional
    public DeploymentRequest decide(UUID deploymentId, HumanDecision decision) {
        if (decision.action() != HumanDecision.Action.APPROVE
                && (decision.comment() == null || decision.comment().isBlank())) {
            throw new IllegalArgumentException(decision.action() + " requires a comment");
        }
        DeploymentRequest d = deployments.findById(deploymentId)
                .orElseThrow(() -> new DeploymentNotFoundException(deploymentId));
        try (var trace = TraceContext.open(d.traceId())) {
            if (d.status() != AWAITING_APPROVAL) {
                throw new DecisionConflictException("Deployment is " + d.status() + ", not awaiting approval");
            }
            ApprovalTask task = tasks.findPending(deploymentId)
                    .orElseThrow(() -> new DecisionConflictException("No open approval task"));
            // Each question re-runs the assessment (an LLM call) and is added to every later prompt, so cap them.
            if (decision.action() == HumanDecision.Action.REQUEST_INFO
                    && tasks.findInfoRequests(deploymentId).size() >= properties.maxQuestions()) {
                throw new DecisionConflictException("This deployment already has " + properties.maxQuestions()
                        + " questions answered; approve or reject it");
            }

            ApprovalTaskStatus taskStatus = switch (decision.action()) {
                case APPROVE -> ApprovalTaskStatus.APPROVED;
                case REJECT -> ApprovalTaskStatus.REJECTED;
                case REQUEST_INFO -> ApprovalTaskStatus.INFO_REQUESTED;
            };
            // Row-level compare-and-set: of two concurrent clicks (or a click racing the timeout), exactly one wins.
            if (!tasks.close(task.id(), taskStatus, decision.approver(), decision.comment(), clock.instant())) {
                throw new DecisionConflictException("Approval task " + task.id() + " was already closed");
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("action", decision.action());
            payload.put("approver", decision.approver());
            payload.put("assignee", task.assignee());
            payload.put("escalationLevel", task.escalationLevel());
            payload.put("taskId", task.id());
            if (decision.comment() != null) {
                payload.put("comment", decision.comment());
            }
            String actor = AuditLog.human(decision.approver());
            audit.record(deploymentId, AuditEventType.HUMAN_DECISION, actor, payload);

            DeploymentStatus next = switch (decision.action()) {
                case APPROVE -> APPROVED;
                case REJECT -> REJECTED;
                case REQUEST_INFO -> ASSESSING;
            };
            transitions.transition(deploymentId, AWAITING_APPROVAL, next, actor, decision.comment());
            if (next != REJECTED) {
                jobQueue.enqueueAdvance(deploymentId);
            }
            metrics.humanDecision(decision.action(), Duration.between(task.createdAt(), clock.instant()));
            return deployments.findById(deploymentId).orElseThrow();
        }
    }

    /**
     * Runs when a task's due time passes. A task already decided is left alone. Otherwise it is handed to the
     * next approver; when the chain is exhausted the task simply stays open. Timeouts never approve.
     */
    @Transactional
    public void onTimeout(long taskId) {
        Optional<ApprovalTask> found = tasks.findById(taskId);
        if (found.isEmpty() || found.get().status() != ApprovalTaskStatus.PENDING) {
            return;
        }
        ApprovalTask task = found.get();
        DeploymentRequest d = deployments.findById(task.deploymentId()).orElseThrow();
        if (d.status() != AWAITING_APPROVAL) {
            return;
        }
        try (var trace = TraceContext.open(d.traceId())) {
            int nextLevel = task.escalationLevel() + 1;
            if (nextLevel >= properties.approvers().size()) {
                audit.record(d.id(), AuditEventType.APPROVAL_ESCALATION_EXHAUSTED, AuditLog.SYSTEM, Map.of(
                        "taskId", task.id(),
                        "assignee", task.assignee(),
                        "waitingSince", task.createdAt().toString(),
                        "note", "No further approvers; the deployment stays pending until a human decides"));
                return;
            }
            String reason = "No decision within " + Duration.between(task.createdAt(), task.dueAt());
            if (!tasks.close(task.id(), ApprovalTaskStatus.ESCALATED, AuditLog.SYSTEM, reason, clock.instant())) {
                return;
            }
            ApprovalTask backup = open(d, task.policyDecisionId(), nextLevel);
            audit.record(d.id(), AuditEventType.APPROVAL_ESCALATED, AuditLog.SYSTEM, Map.of(
                    "fromTaskId", task.id(),
                    "fromAssignee", task.assignee(),
                    "toTaskId", backup.id(),
                    "toAssignee", backup.assignee(),
                    "escalationLevel", nextLevel,
                    "reason", reason));
            metrics.escalation();
        }
    }

    private ApprovalTask open(DeploymentRequest d, long policyDecisionId, int level) {
        Instant now = clock.instant();
        Instant dueAt = now.plus(timeout());
        ApprovalTask task = tasks.insert(d.id(), policyDecisionId, properties.approvers().get(level), level, dueAt, now);
        jobQueue.enqueue(JobType.APPROVAL_TIMEOUT, d.id(), Map.of("taskId", task.id()), dueAt);
        audit.record(d.id(), AuditEventType.APPROVAL_REQUESTED, AuditLog.SYSTEM, Map.of(
                "taskId", task.id(),
                "assignee", task.assignee(),
                "escalationLevel", level,
                "dueAt", dueAt.toString()));
        return task;
    }
}
