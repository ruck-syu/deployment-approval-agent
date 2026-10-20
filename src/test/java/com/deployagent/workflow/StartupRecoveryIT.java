package com.deployagent.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.audit.AuditEventType;
import com.deployagent.context.ContextSnapshot;
import com.deployagent.context.DiffSummary;
import com.deployagent.context.FileChange;
import com.deployagent.context.ServiceInfo;
import com.deployagent.context.TestResults;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.job.JobWorker;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class StartupRecoveryIT extends IntegrationTest {

    @Autowired
    DeploymentService deploymentService;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    StartupRecovery recovery;
    @Autowired
    JobWorker worker;
    @Autowired
    AuditLog audit;

    @Test
    void deploymentStrandedMidAssessmentIsResumed() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");
        // Simulate a crash: context was gathered, the row reached ASSESSING, and the process died with its job.
        deployments.saveContext(d.id(), new ContextSnapshot(
                DiffSummary.fromChanges(List.of(new FileChange("docs/faq.md", 5, 1)), "test"),
                new TestResults(true, 10, 0, 0, 0.0), List.of(), new ServiceInfo("docs-portal", 3, true),
                Instant.now()), Instant.now());
        jdbc.sql("UPDATE deployment_request SET status = 'ASSESSING' WHERE id = :id").param("id", d.id()).update();
        jdbc.sql("DELETE FROM job").update();

        int resumed = recovery.recover();
        worker.drain();

        assertThat(resumed).isEqualTo(1);
        assertThat(deployments.findById(d.id()).orElseThrow().status()).isEqualTo(DeploymentStatus.DONE);
        assertThat(audit.forDeployment(d.id())).anyMatch(e -> e.type() == AuditEventType.RECOVERED_ON_STARTUP);
    }

    @Test
    void jobLeftRunningByADeadProcessIsReclaimed() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");
        jdbc.sql("UPDATE job SET status = 'RUNNING', locked_by = 'dead', locked_at = now()").update();

        recovery.recover();
        worker.drain();

        assertThat(deployments.findById(d.id()).orElseThrow().status()).isEqualTo(DeploymentStatus.DONE);
    }

    @Test
    void deploymentsThatAlreadyHaveAJobAreNotDuplicated() {
        TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");

        assertThat(recovery.recover()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM job").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void awaitingApprovalAndTerminalDeploymentsAreLeftAlone() {
        DeploymentRequest waiting = TestDeployments.create(deploymentService, "a", Environment.DEV, "1");
        DeploymentRequest done = TestDeployments.create(deploymentService, "b", Environment.DEV, "2");
        jdbc.sql("DELETE FROM job").update();
        jdbc.sql("UPDATE deployment_request SET status = 'AWAITING_APPROVAL' WHERE id = :id")
                .param("id", waiting.id()).update();
        jdbc.sql("UPDATE deployment_request SET status = 'DONE' WHERE id = :id").param("id", done.id()).update();

        assertThat(recovery.recover()).isZero();
    }
}
