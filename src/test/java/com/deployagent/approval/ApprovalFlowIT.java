package com.deployagent.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.approval.HumanDecision.Action;
import com.deployagent.assessment.AssessmentRepository;
import com.deployagent.assessment.StoredAssessment;
import com.deployagent.audit.AuditEvent;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.job.Job;
import com.deployagent.job.JobRepository;
import com.deployagent.job.JobStatus;
import com.deployagent.job.JobType;
import com.deployagent.job.JobWorker;
import com.deployagent.policy.FiredRule;
import com.deployagent.policy.PolicyDecisionRepository;
import com.deployagent.policy.PolicyOutcome;
import com.deployagent.policy.PolicyRules;
import com.deployagent.policy.StoredPolicyDecision;
import com.deployagent.workflow.StartupRecovery;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ApprovalFlowIT extends IntegrationTest {

    private static final String QUESTION = "Was the schema migration rehearsed on a production snapshot?";

    @Autowired
    DeploymentService deploymentService;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    ApprovalService approvals;
    @Autowired
    ApprovalTaskRepository tasks;
    @Autowired
    AssessmentRepository assessments;
    @Autowired
    PolicyDecisionRepository policyDecisions;
    @Autowired
    JobRepository jobs;
    @Autowired
    JobWorker worker;
    @Autowired
    AuditLog audit;
    @Autowired
    StartupRecovery recovery;

    /** The seeded payments change scores HIGH in staging, so only the risk rule sends it to a human. */
    private DeploymentRequest awaitingApproval() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "payments-api", Environment.STAGING,
                TestDeployments.RISKY_PAYMENTS_COMMIT);
        worker.drain();
        assertThat(status(d)).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        return d;
    }

    private DeploymentStatus status(DeploymentRequest d) {
        return deployments.findById(d.id()).orElseThrow().status();
    }

    private ApprovalTask pendingTask(DeploymentRequest d) {
        return tasks.findPending(d.id()).orElseThrow();
    }

    private void fireDueTimeouts() {
        jdbc.sql("UPDATE job SET run_at = now() - interval '1 second' WHERE type = 'APPROVAL_TIMEOUT' "
                + "AND status = 'PENDING'").update();
        worker.drain();
    }

    private List<AuditEventType> auditTypes(DeploymentRequest d) {
        return audit.forDeployment(d.id()).stream().map(AuditEvent::type).toList();
    }

    @Test
    void needsHumanOpensATaskForThePrimaryApproverWithATimeoutJob() {
        DeploymentRequest d = awaitingApproval();

        ApprovalTask task = pendingTask(d);
        assertThat(task.assignee()).isEqualTo("release-manager");
        assertThat(task.escalationLevel()).isZero();
        assertThat(Duration.between(task.createdAt(), task.dueAt())).isEqualTo(approvals.timeout());

        List<Job> timeouts = jobs.findByDeployment(d.id()).stream()
                .filter(j -> j.type() == JobType.APPROVAL_TIMEOUT).toList();
        assertThat(timeouts).singleElement().satisfies(j -> {
            assertThat(j.status()).isEqualTo(JobStatus.PENDING);
            assertThat(j.runAt()).isEqualTo(task.dueAt());
            assertThat(j.payload().get("taskId").asLong()).isEqualTo(task.id());
        });

        StoredPolicyDecision decision = policyDecisions.findByDeployment(d.id()).getFirst();
        assertThat(decision.outcome()).isEqualTo(PolicyOutcome.NEEDS_HUMAN);
        assertThat(decision.firedRules()).extracting(FiredRule::ruleId).containsExactly(PolicyRules.RISK_THRESHOLD);
        assertThat(decision.policyConfig().get("riskThreshold").asDouble()).isEqualTo(0.5);
        assertThat(auditTypes(d)).contains(AuditEventType.POLICY_EVALUATED, AuditEventType.APPROVAL_REQUESTED);
    }

    @Test
    void approvalRunsTheDeploymentToDone() {
        DeploymentRequest d = awaitingApproval();

        approvals.decide(d.id(), new HumanDecision(Action.APPROVE, null, "alice"));
        assertThat(status(d)).isEqualTo(DeploymentStatus.APPROVED);
        worker.drain();

        assertThat(status(d)).isEqualTo(DeploymentStatus.DONE);
        ApprovalTask task = tasks.findByDeployment(d.id()).getFirst();
        assertThat(task.status()).isEqualTo(ApprovalTaskStatus.APPROVED);
        assertThat(task.decidedBy()).isEqualTo("alice");
        assertThat(audit.forDeployment(d.id())).anySatisfy(e -> {
            assertThat(e.type()).isEqualTo(AuditEventType.HUMAN_DECISION);
            assertThat(e.actor()).isEqualTo("human:alice");
            assertThat(e.payload().get("action").asText()).isEqualTo("APPROVE");
            assertThat(e.traceId()).isEqualTo(d.traceId());
        });
    }

    @Test
    void rejectionEndsTheWorkflowAndKeepsTheComment() {
        DeploymentRequest d = awaitingApproval();

        approvals.decide(d.id(), new HumanDecision(Action.REJECT, "Not during the sale", "alice"));
        worker.drain();

        assertThat(status(d)).isEqualTo(DeploymentStatus.REJECTED);
        assertThat(tasks.findByDeployment(d.id()).getFirst().decisionComment()).isEqualTo("Not during the sale");
        assertThat(auditTypes(d)).doesNotContain(AuditEventType.DEPLOYMENT_EXECUTED);
    }

    @Test
    void requestInfoReassessesWithTheQuestionAndReturnsToTheApprover() {
        DeploymentRequest d = awaitingApproval();

        approvals.decide(d.id(), new HumanDecision(Action.REQUEST_INFO, QUESTION, "alice"));
        assertThat(status(d)).isEqualTo(DeploymentStatus.ASSESSING);
        worker.drain();

        assertThat(status(d)).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        List<StoredAssessment> rounds = assessments.findByDeployment(d.id());
        assertThat(rounds).hasSize(2);
        assertThat(rounds.get(0).humanQuestion()).isNull();
        assertThat(rounds.get(1).humanQuestion()).isEqualTo(QUESTION);

        // However low the new score, a human who asked a question gets to make the call.
        StoredPolicyDecision latest = policyDecisions.findByDeployment(d.id()).getLast();
        assertThat(latest.firedRules()).extracting(FiredRule::ruleId).contains(PolicyRules.HUMAN_ALREADY_INVOLVED);

        List<ApprovalTask> all = tasks.findByDeployment(d.id());
        assertThat(all).extracting(ApprovalTask::status)
                .containsExactly(ApprovalTaskStatus.INFO_REQUESTED, ApprovalTaskStatus.PENDING);
        assertThat(all.getLast().assignee()).isEqualTo("release-manager");
        assertThat(all.getLast().policyDecisionId()).isEqualTo(latest.id());
    }

    @Test
    void timeoutEscalatesToTheBackupApprover() {
        DeploymentRequest d = awaitingApproval();
        ApprovalTask original = pendingTask(d);

        fireDueTimeouts();

        assertThat(status(d)).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        assertThat(tasks.findById(original.id()).orElseThrow().status()).isEqualTo(ApprovalTaskStatus.ESCALATED);
        ApprovalTask backup = pendingTask(d);
        assertThat(backup.assignee()).isEqualTo("eng-lead-on-call");
        assertThat(backup.escalationLevel()).isEqualTo(1);
        assertThat(audit.forDeployment(d.id())).anySatisfy(e -> {
            assertThat(e.type()).isEqualTo(AuditEventType.APPROVAL_ESCALATED);
            assertThat(e.payload().get("fromAssignee").asText()).isEqualTo("release-manager");
            assertThat(e.payload().get("toAssignee").asText()).isEqualTo("eng-lead-on-call");
        });
        assertThat(jobs.hasTimeoutJob(backup.id())).isTrue();
    }

    @Test
    void exhaustedEscalationKeepsWaitingAndNeverAutoApproves() {
        DeploymentRequest d = awaitingApproval();

        fireDueTimeouts();
        fireDueTimeouts();
        fireDueTimeouts();

        assertThat(status(d)).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        assertThat(pendingTask(d).assignee()).isEqualTo("eng-lead-on-call");
        assertThat(auditTypes(d)).filteredOn(t -> t == AuditEventType.APPROVAL_ESCALATION_EXHAUSTED).hasSize(1);
        assertThat(auditTypes(d)).filteredOn(t -> t == AuditEventType.APPROVAL_ESCALATED).hasSize(1);

        // A human can still decide afterwards.
        approvals.decide(d.id(), new HumanDecision(Action.APPROVE, "Finally looked", "bob"));
        worker.drain();
        assertThat(status(d)).isEqualTo(DeploymentStatus.DONE);
    }

    @Test
    void timeoutAfterAHumanDecidedDoesNothing() {
        DeploymentRequest d = awaitingApproval();
        approvals.decide(d.id(), new HumanDecision(Action.APPROVE, null, "alice"));

        fireDueTimeouts();

        assertThat(status(d)).isEqualTo(DeploymentStatus.DONE);
        assertThat(auditTypes(d)).doesNotContain(AuditEventType.APPROVAL_ESCALATED,
                AuditEventType.APPROVAL_ESCALATION_EXHAUSTED);
    }

    @Test
    void reassessmentAfterEscalationStaysWithTheBackupApprover() {
        DeploymentRequest d = awaitingApproval();
        fireDueTimeouts();

        approvals.decide(d.id(), new HumanDecision(Action.REQUEST_INFO, QUESTION, "eng-lead"));
        worker.drain();

        ApprovalTask task = pendingTask(d);
        assertThat(task.assignee()).isEqualTo("eng-lead-on-call");
        assertThat(task.escalationLevel()).isEqualTo(1);
    }

    @Test
    void decidingADeploymentThatIsNotAwaitingApprovalConflicts() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "safe-1");
        worker.drain();

        assertThatThrownBy(() -> approvals.decide(d.id(), new HumanDecision(Action.APPROVE, null, "alice")))
                .isInstanceOf(DecisionConflictException.class)
                .hasMessageContaining("DONE");
    }

    @Test
    void aSecondDecisionIsRefused() {
        DeploymentRequest d = awaitingApproval();
        approvals.decide(d.id(), new HumanDecision(Action.APPROVE, null, "alice"));

        assertThatThrownBy(() -> approvals.decide(d.id(), new HumanDecision(Action.REJECT, "no", "bob")))
                .isInstanceOf(DecisionConflictException.class);
    }

    @Test
    void concurrentDecisionsHaveExactlyOneWinner() throws Exception {
        DeploymentRequest d = awaitingApproval();
        CountDownLatch start = new CountDownLatch(1);
        List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (HumanDecision decision : List.of(new HumanDecision(Action.APPROVE, null, "alice"),
                new HumanDecision(Action.REJECT, "Too risky", "bob"))) {
            pool.submit(() -> {
                start.await();
                try {
                    approvals.decide(d.id(), decision);
                    outcomes.add("won:" + decision.action());
                } catch (DecisionConflictException e) {
                    outcomes.add("conflict");
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        assertThat(outcomes).hasSize(2).containsOnlyOnce("conflict");
        assertThat(auditTypes(d)).filteredOn(t -> t == AuditEventType.HUMAN_DECISION).hasSize(1);
        DeploymentStatus finalStatus = status(d);
        assertThat(finalStatus).isIn(DeploymentStatus.APPROVED, DeploymentStatus.REJECTED);
        assertThat(outcomes).contains(finalStatus == DeploymentStatus.APPROVED ? "won:APPROVE" : "won:REJECT");
    }

    @Test
    void rejectAndRequestInfoNeedAComment() {
        DeploymentRequest d = awaitingApproval();

        assertThatThrownBy(() -> approvals.decide(d.id(), new HumanDecision(Action.REJECT, " ", "alice")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.decide(d.id(), new HumanDecision(Action.REQUEST_INFO, null, "alice")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(status(d)).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
    }

    @Test
    void questionsPerDeploymentAreCapped() {
        DeploymentRequest d = awaitingApproval();
        for (int i = 1; i <= 5; i++) {
            approvals.decide(d.id(), new HumanDecision(Action.REQUEST_INFO, "Question " + i, "alice"));
            worker.drain();
        }

        assertThatThrownBy(() -> approvals.decide(d.id(), new HumanDecision(Action.REQUEST_INFO, "One more?", "alice")))
                .isInstanceOf(DecisionConflictException.class)
                .hasMessageContaining("already has 5 questions");
        assertThat(pendingTask(d).status()).isEqualTo(ApprovalTaskStatus.PENDING);

        approvals.decide(d.id(), new HumanDecision(Action.REJECT, "Enough questions", "alice"));
        assertThat(status(d)).isEqualTo(DeploymentStatus.REJECTED);
    }

    @Test
    void startupRecoveryRestoresAMissingTimeoutJob() {
        DeploymentRequest d = awaitingApproval();
        ApprovalTask task = pendingTask(d);
        // Simulate the timeout job having failed permanently.
        jdbc.sql("UPDATE job SET status = 'FAILED' WHERE type = 'APPROVAL_TIMEOUT'").update();

        assertThat(recovery.recover()).isEqualTo(1);

        assertThat(jobs.hasTimeoutJob(task.id())).isTrue();
        assertThat(recovery.recover()).isZero();
    }
}
