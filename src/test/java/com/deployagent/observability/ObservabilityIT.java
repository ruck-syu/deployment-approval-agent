package com.deployagent.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.approval.ApprovalService;
import com.deployagent.approval.HumanDecision;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.Environment;
import com.deployagent.job.JobWorker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The registry is shared by every test in the context, so each assertion compares against a before value.
 * {@code @AutoConfigureObservability} is needed because Spring Boot tests disable metric exporters by default.
 */
@AutoConfigureObservability(tracing = false)
class ObservabilityIT extends IntegrationTest {

    @Autowired
    MeterRegistry registry;
    @Autowired
    DeploymentService deploymentService;
    @Autowired
    ApprovalService approvals;
    @Autowired
    JobWorker worker;
    @Autowired
    MockMvc mvc;

    private double counter(String name, String... tags) {
        Counter c = registry.find(name).tags(tags).counter();
        return c == null ? 0 : c.count();
    }

    private long timerCount(String name, String... tags) {
        Timer t = registry.find(name).tags(tags).timer();
        return t == null ? 0 : t.count();
    }

    @Test
    void anAutoApprovedDeploymentIsCounted() {
        double decisions = counter("deployagent.policy.decisions", "outcome", "AUTO_APPROVE");
        double assessments = counter("deployagent.assessments", "assessor", "rule-based", "fallback", "false");
        long latency = timerCount("deployagent.decision.latency", "outcome", "AUTO_APPROVE");

        TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");
        worker.drain();

        assertThat(counter("deployagent.policy.decisions", "outcome", "AUTO_APPROVE")).isEqualTo(decisions + 1);
        assertThat(counter("deployagent.assessments", "assessor", "rule-based", "fallback", "false"))
                .isEqualTo(assessments + 1);
        assertThat(timerCount("deployagent.decision.latency", "outcome", "AUTO_APPROVE")).isEqualTo(latency + 1);
        assertThat(registry.get("deployagent.policy.decisions.ratio").tag("outcome", "AUTO_APPROVE").gauge().value())
                .isGreaterThan(0).isLessThanOrEqualTo(1);
    }

    @Test
    void aHumanApprovalRecordsTheDecisionAndHowLongItWaited() {
        double approved = counter("deployagent.human.decisions", "action", "APPROVE");
        long waits = timerCount("deployagent.approval.wait", "action", "APPROVE");

        var d = TestDeployments.create(deploymentService, "payments-api", Environment.STAGING,
                TestDeployments.RISKY_PAYMENTS_COMMIT);
        worker.drain();
        approvals.decide(d.id(), new HumanDecision(HumanDecision.Action.APPROVE, null, "alice"));

        assertThat(counter("deployagent.human.decisions", "action", "APPROVE")).isEqualTo(approved + 1);
        assertThat(timerCount("deployagent.approval.wait", "action", "APPROVE")).isEqualTo(waits + 1);
    }

    @Test
    void metricsAreScrapeableByPrometheus() throws Exception {
        TestDeployments.create(deploymentService, "docs-portal", Environment.DEV, "abc123");
        worker.drain();

        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("deployagent_policy_decisions_total{")))
                .andExpect(content().string(containsString("deployagent_decision_latency_seconds_bucket{")));
    }
}
