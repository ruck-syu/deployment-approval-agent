package com.deployagent.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.audit.AuditEvent;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.job.JobRepository;
import com.deployagent.job.JobStatus;
import com.deployagent.job.JobType;
import com.deployagent.job.JobWorker;
import com.deployagent.policy.FiredRule;
import com.deployagent.policy.PolicyDecisionRepository;
import com.deployagent.policy.PolicyOutcome;
import com.deployagent.policy.PolicyRules;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WorkflowIT extends IntegrationTest {

    @Autowired
    DeploymentService deploymentService;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    JobWorker worker;
    @Autowired
    AuditLog audit;
    @Autowired
    PolicyDecisionRepository policyDecisions;
    @Autowired
    JobRepository jobs;

    @Test
    void lowRiskDeploymentRunsToDone() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");

        worker.drain();

        assertThat(deployments.findById(d.id()).orElseThrow().status()).isEqualTo(DeploymentStatus.DONE);
        List<String> transitions = audit.forDeployment(d.id()).stream()
                .filter(e -> e.type() == AuditEventType.STATE_CHANGED)
                .map(e -> e.payload().get("to").asText())
                .toList();
        assertThat(transitions).containsExactly("GATHERING_CONTEXT", "ASSESSING", "APPROVED", "DEPLOYING", "DONE");
    }

    @Test
    void highRiskDeploymentStopsAtAwaitingApproval() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "payments-api", Environment.STAGING,
                TestDeployments.RISKY_PAYMENTS_COMMIT);

        worker.drain();

        assertThat(deployments.findById(d.id()).orElseThrow().status())
                .isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
    }

    @Test
    void auditTrailCarriesTheDeploymentTraceId() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");

        worker.drain();

        List<AuditEvent> events = audit.forDeployment(d.id());
        assertThat(events).filteredOn(e -> e.type() == AuditEventType.STATE_CHANGED)
                .allSatisfy(e -> assertThat(e.traceId()).isEqualTo(d.traceId()));
    }

    @Test
    void autoApprovalRecordsThatNoRuleFired() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");

        worker.drain();

        assertThat(policyDecisions.findByDeployment(d.id())).singleElement().satisfies(p -> {
            assertThat(p.outcome()).isEqualTo(PolicyOutcome.AUTO_APPROVE);
            assertThat(p.firedRules()).isEmpty();
        });
    }

    @Test
    void lowRiskDeployScheduledForFridayEveningNeedsAHuman() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123",
                TestDeployments.FRIDAY_EVENING);

        worker.drain();

        assertThat(deployments.findById(d.id()).orElseThrow().status())
                .isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        assertThat(policyDecisions.findByDeployment(d.id()).getFirst().firedRules())
                .extracting(FiredRule::ruleId).containsExactly(PolicyRules.FREEZE_WINDOW);
    }

    @Test
    void approvedDeploymentWaitsForItsScheduledTime() {
        Instant tomorrow = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        // Keep the slot out of the freeze window whatever day the suite runs on.
        Instant slot = TestDeployments.SAFE_SLOT.plus(
                ChronoUnit.DAYS.between(TestDeployments.SAFE_SLOT, tomorrow) / 7 * 7 + 7, ChronoUnit.DAYS);
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123",
                slot);

        worker.drain();

        assertThat(deployments.findById(d.id()).orElseThrow().status()).isEqualTo(DeploymentStatus.APPROVED);
        assertThat(audit.forDeployment(d.id())).anyMatch(e -> e.type() == AuditEventType.DEPLOYMENT_SCHEDULED);
        assertThat(jobs.findByDeployment(d.id())).filteredOn(j -> j.status() == JobStatus.PENDING).singleElement()
                .satisfies(j -> {
                    assertThat(j.type()).isEqualTo(JobType.ADVANCE);
                    assertThat(j.runAt()).isEqualTo(slot);
                });

        // Let the scheduled time arrive.
        jdbc.sql("UPDATE deployment_request SET scheduled_for = now() - interval '1 minute'").update();
        jdbc.sql("UPDATE job SET run_at = now() WHERE status = 'PENDING'").update();
        worker.drain();
        assertThat(deployments.findById(d.id()).orElseThrow().status()).isEqualTo(DeploymentStatus.DONE);
    }
}
