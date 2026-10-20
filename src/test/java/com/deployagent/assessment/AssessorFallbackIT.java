package com.deployagent.assessment;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.job.JobWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/** Gemini selected but no API key: the pipeline must still complete, on the rule-based assessor, and say so. */
@TestPropertySource(properties = "app.assessor.provider=gemini")
class AssessorFallbackIT extends IntegrationTest {

    @Autowired
    DeploymentService deploymentService;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    AssessmentRepository assessments;
    @Autowired
    AuditLog audit;
    @Autowired
    JobWorker worker;

    @Test
    void missingApiKeyFallsBackToRuleBasedAndIsRecorded() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "payments-api", Environment.STAGING,
                TestDeployments.RISKY_PAYMENTS_COMMIT);

        worker.drain();

        assertThat(deployments.findById(d.id()).orElseThrow().status()).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        AssessmentMetadata m = assessments.findLatest(d.id()).orElseThrow().assessment().metadata();
        assertThat(m.requestedAssessor()).isEqualTo("gemini");
        assertThat(m.assessor()).isEqualTo("rule-based");
        assertThat(m.fallbackUsed()).isTrue();
        assertThat(m.fallbackReason()).isEqualTo(FallbackReason.NOT_CONFIGURED);
        assertThat(audit.forDeployment(d.id())).anySatisfy(e -> {
            assertThat(e.type()).isEqualTo(AuditEventType.ASSESSOR_FALLBACK);
            assertThat(e.payload().get("reason").asText()).isEqualTo("NOT_CONFIGURED");
            assertThat(e.traceId()).isEqualTo(d.traceId());
        });
    }
}
