package com.deployagent.executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.approval.ApprovalService;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.job.JobWorker;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@TestPropertySource(properties = "app.demo.enabled=false")
class DemoModeOffIT extends IntegrationTest {

    @Autowired
    DeploymentService deploymentService;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    ApprovalService approvals;
    @Autowired
    AuditLog audit;
    @Autowired
    JobWorker worker;
    @Autowired
    MockMvc mvc;

    @Test
    void approvedDeploymentsFailClearlyInsteadOfPretendingToDeploy() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");
        worker.drain();

        assertThat(deployments.findById(d.id()).orElseThrow().status()).isEqualTo(DeploymentStatus.FAILED);
        assertThat(audit.forDeployment(d.id()))
                .filteredOn(e -> e.type() == AuditEventType.DEPLOYMENT_EXECUTED)
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.payload().get("success").asBoolean()).isFalse();
                    assertThat(e.payload().get("message").asText()).contains("No deployment executor is configured");
                });
    }

    @Test
    void demoEndpointsAreHiddenAndApprovalsUseTheRealTimeout() throws Exception {
        mvc.perform(post("/api/demo/seed")).andExpect(status().isNotFound());
        assertThat(approvals.timeout()).isEqualTo(Duration.ofHours(4));
    }
}
