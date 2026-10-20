package com.deployagent.workflow;

import static com.deployagent.deployment.DeploymentStatus.*;

import com.deployagent.approval.ApprovalService;
import com.deployagent.assessment.AssessmentRepository;
import com.deployagent.assessment.AssessmentRequest;
import com.deployagent.assessment.RiskAssessment;
import com.deployagent.assessment.RiskAssessor;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.context.ContextGatherer;
import com.deployagent.context.ContextSnapshot;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStateMachine;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.TransitionService;
import com.deployagent.executor.DeploymentExecutor;
import com.deployagent.job.JobQueue;
import com.deployagent.job.JobType;
import com.deployagent.observability.DeploymentMetrics;
import com.deployagent.observability.TraceContext;
import com.deployagent.policy.FiredRule;
import com.deployagent.policy.PolicyDecision;
import com.deployagent.policy.PolicyDecisionRepository;
import com.deployagent.policy.PolicyEngine;
import com.deployagent.policy.PolicyInput;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Drives a deployment through the automated part of the state machine.
 *
 * <p>Each step reads the current persisted status and does the work for that status, so running
 * {@link #advance} again after a crash simply resumes from wherever the row was left.
 */
@Service
public class WorkflowEngine {

    private static final Logger log = LoggerFactory.getLogger(WorkflowEngine.class);

    private final DeploymentRepository deployments;
    private final TransitionService transitions;
    private final ContextGatherer contextGatherer;
    private final AssessmentRepository assessments;
    private final RiskAssessor riskAssessor;
    private final PolicyEngine policyEngine;
    private final PolicyDecisionRepository policyDecisions;
    private final ApprovalService approvals;
    private final DeploymentExecutor executor;
    private final JobQueue jobQueue;
    private final AuditLog audit;
    private final DeploymentMetrics metrics;
    private final TransactionTemplate tx;
    private final Clock clock;

    public WorkflowEngine(DeploymentRepository deployments, TransitionService transitions,
            ContextGatherer contextGatherer, AssessmentRepository assessments, RiskAssessor riskAssessor,
            PolicyEngine policyEngine, PolicyDecisionRepository policyDecisions, ApprovalService approvals,
            DeploymentExecutor executor, JobQueue jobQueue, AuditLog audit, DeploymentMetrics metrics,
            TransactionTemplate tx, Clock clock) {
        this.deployments = deployments;
        this.transitions = transitions;
        this.contextGatherer = contextGatherer;
        this.assessments = assessments;
        this.riskAssessor = riskAssessor;
        this.policyEngine = policyEngine;
        this.policyDecisions = policyDecisions;
        this.approvals = approvals;
        this.executor = executor;
        this.jobQueue = jobQueue;
        this.audit = audit;
        this.metrics = metrics;
        this.tx = tx;
        this.clock = clock;
    }

    public void advance(UUID deploymentId) {
        // Bounded so a bug can never spin forever; the longest path has six steps.
        for (int step = 0; step < 10; step++) {
            DeploymentRequest d = deployments.findById(deploymentId)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown deployment " + deploymentId));
            try (var trace = TraceContext.open(d.traceId())) {
                if (!runStep(d)) {
                    return;
                }
            }
        }
        log.warn("Deployment {} did not settle within the step limit", deploymentId);
    }

    /** Returns true if the deployment moved and another step may follow. */
    private boolean runStep(DeploymentRequest d) {
        return switch (d.status()) {
            case RECEIVED -> {
                transitions.transition(d.id(), RECEIVED, GATHERING_CONTEXT, AuditLog.SYSTEM, null);
                yield true;
            }
            case GATHERING_CONTEXT -> gatherContext(d);
            case ASSESSING -> assess(d);
            case APPROVED -> startDeployment(d);
            case DEPLOYING -> deploy(d);
            case AWAITING_APPROVAL, REJECTED, DONE, FAILED -> false;
        };
    }

    /** Tools may be slow (GitHub), so they run outside a transaction; a crash here just gathers again. */
    private boolean gatherContext(DeploymentRequest d) {
        ContextSnapshot context = contextGatherer.gather(d);
        deployments.saveContext(d.id(), context, clock.instant());
        transitions.transition(d.id(), GATHERING_CONTEXT, ASSESSING, AuditLog.SYSTEM, null);
        return true;
    }

    /**
     * The assessor (possibly a slow LLM call) runs outside any transaction. Its result, the policy decision,
     * the state change and any approval task are then committed together; if another worker already moved
     * the deployment, the compare-and-set transition fails and nothing from this attempt is kept.
     */
    private boolean assess(DeploymentRequest d) {
        List<String> questions = approvals.questionsFor(d.id());
        RiskAssessment assessment = riskAssessor.assess(new AssessmentRequest(d, d.context(), questions, null));
        PolicyDecision decision = policyEngine.evaluate(
                PolicyInput.of(d, d.context(), assessment, !questions.isEmpty()));
        DeploymentStatus next = switch (decision.outcome()) {
            case AUTO_APPROVE -> APPROVED;
            case NEEDS_HUMAN -> AWAITING_APPROVAL;
            case REJECT -> REJECTED;
        };

        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            String question = questions.isEmpty() ? null : questions.get(questions.size() - 1);
            long assessmentId = assessments.insert(d.id(), assessment, question, now);
            Map<String, Object> assessed = new LinkedHashMap<>();
            assessed.put("assessmentId", assessmentId);
            assessed.put("riskScore", assessment.riskScore());
            assessed.put("level", assessment.level());
            assessed.put("confidence", assessment.confidence());
            assessed.put("assessor", assessment.metadata().assessor());
            assessed.put("fallbackUsed", assessment.metadata().fallbackUsed());
            audit.record(d.id(), AuditEventType.ASSESSMENT_COMPLETED, AuditLog.agent(assessment.metadata().assessor()),
                    assessed);

            long decisionId = policyDecisions.insert(d.id(), assessmentId, decision, policyEngine.configSnapshot(), now);
            audit.record(d.id(), AuditEventType.POLICY_EVALUATED, AuditLog.POLICY_ENGINE, Map.of(
                    "policyDecisionId", decisionId,
                    "outcome", decision.outcome(),
                    "firedRules", decision.firedRules(),
                    "evaluatedRules", decision.evaluatedRules()));

            transitions.transition(d.id(), ASSESSING, next, AuditLog.POLICY_ENGINE, summarise(decision));
            if (next == AWAITING_APPROVAL) {
                approvals.requestApproval(d, decisionId);
            }
        });
        // Recorded only after the commit, so a lost compare-and-set race is not counted. A re-assessment is timed
        // from the approver's question (when the deployment re-entered ASSESSING), not from the original request.
        Instant started = questions.isEmpty() ? d.createdAt() : d.updatedAt();
        metrics.policyDecision(decision.outcome(), assessment.metadata(), Duration.between(started, clock.instant()));
        return next == APPROVED;
    }

    private static String summarise(PolicyDecision decision) {
        if (decision.firedRules().isEmpty()) {
            return "No policy rule fired";
        }
        return String.join("; ", decision.firedRules().stream().map(FiredRule::reason).toList());
    }

    /** Approved deployments with a future scheduled time wait in APPROVED; the job queue wakes them on time. */
    private boolean startDeployment(DeploymentRequest d) {
        if (d.scheduledFor().isAfter(clock.instant())) {
            if (jobQueue.enqueue(JobType.ADVANCE, d.id(), Map.of(), d.scheduledFor())) {
                audit.record(d.id(), AuditEventType.DEPLOYMENT_SCHEDULED, AuditLog.SYSTEM,
                        Map.of("scheduledFor", d.scheduledFor().toString()));
            }
            return false;
        }
        transitions.transition(d.id(), APPROVED, DEPLOYING, AuditLog.SYSTEM, null);
        return true;
    }

    private boolean deploy(DeploymentRequest d) {
        DeploymentExecutor.ExecutionResult result = executor.execute(d);
        audit.record(d.id(), AuditEventType.DEPLOYMENT_EXECUTED, AuditLog.SYSTEM,
                Map.of("success", result.success(), "message", result.message()));
        transitions.transition(d.id(), DEPLOYING, result.success() ? DONE : FAILED, AuditLog.SYSTEM,
                result.message());
        return false;
    }

    /** Used when a job exhausts its retries: park the deployment in FAILED if the state machine allows it. */
    public void markFailed(UUID deploymentId, String reason) {
        deployments.findById(deploymentId).ifPresent(d -> {
            if (DeploymentStateMachine.canTransition(d.status(), FAILED)) {
                try (var trace = TraceContext.open(d.traceId())) {
                    audit.record(d.id(), AuditEventType.JOB_FAILED, AuditLog.SYSTEM, Map.of("error", reason));
                    transitions.transition(d.id(), d.status(), FAILED, AuditLog.SYSTEM, reason);
                }
            }
        });
    }
}
