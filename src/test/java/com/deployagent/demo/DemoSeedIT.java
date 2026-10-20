package com.deployagent.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deployagent.IntegrationTest;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.context.SensitiveArea;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.job.JobWorker;
import com.deployagent.policy.FiredRule;
import com.deployagent.policy.PolicyDecisionRepository;
import com.deployagent.policy.PolicyOutcome;
import com.deployagent.policy.PolicyProperties;
import com.deployagent.policy.PolicyRules;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

class DemoSeedIT extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    JobWorker worker;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    PolicyDecisionRepository policyDecisions;
    @Autowired
    AuditLog audit;
    @Autowired
    PolicyProperties policy;

    /** Scenario key to deployment id. */
    final Map<String, UUID> seeded = new HashMap<>();
    final Map<String, PolicyOutcome> expected = new HashMap<>();

    @BeforeEach
    void seed() throws Exception {
        String json = mvc.perform(post("/api/demo/seed"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$", hasSize(6)))
                .andExpect(jsonPath("$[0].expectedOutcome").value("AUTO_APPROVE"))
                .andReturn().getResponse().getContentAsString();
        for (JsonNode s : objectMapper.readTree(json)) {
            seeded.put(s.get("key").asText(), UUID.fromString(s.get("deploymentId").asText()));
            expected.put(s.get("key").asText(), PolicyOutcome.valueOf(s.get("expectedOutcome").asText()));
        }
        worker.drain();
    }

    private DeploymentRequest deployment(String key) {
        return deployments.findById(seeded.get(key)).orElseThrow();
    }

    private List<String> firedRules(String key) {
        return policyDecisions.findByDeployment(seeded.get(key)).getLast().firedRules().stream()
                .map(FiredRule::ruleId).toList();
    }

    @Test
    void everyScenarioGathersContextThroughTheFourTools() {
        assertThat(seeded.values()).allSatisfy(id -> assertThat(audit.forDeployment(id))
                .filteredOn(e -> e.type() == AuditEventType.TOOL_CALLED)
                .extracting(e -> e.payload().get("tool").asText())
                .containsExactly("getDiff", "getTestResults", "getRecentIncidents", "getServiceTier"));
    }

    @Test
    void everyScenarioReachesItsExpectedOutcomeWithTheRuleBasedAssessor() {
        // Scenarios scheduled "now" legitimately need a human if the suite happens to run inside a freeze window.
        ZonedDateTime now = ZonedDateTime.now(policy.timezone());
        boolean frozenNow = policy.freezeWindows().stream()
                .anyMatch(w -> w.contains(now.getDayOfWeek(), now.toLocalTime()));

        assertThat(expected).allSatisfy((key, outcome) -> {
            PolicyOutcome want = frozenNow && outcome == PolicyOutcome.AUTO_APPROVE ? PolicyOutcome.NEEDS_HUMAN
                    : outcome;
            assertThat(policyDecisions.findByDeployment(seeded.get(key)).getLast().outcome())
                    .as(key).isEqualTo(want);
        });
    }

    @Test
    void lowConfidenceAndRiskyPaymentsEachFireTheirOwnRule() {
        assertThat(firedRules("low-confidence")).contains(PolicyRules.LOW_CONFIDENCE)
                .doesNotContain(PolicyRules.RISK_THRESHOLD);
        assertThat(firedRules("risky-payments")).contains(PolicyRules.RISK_THRESHOLD)
                .doesNotContain(PolicyRules.LOW_CONFIDENCE, PolicyRules.PRODUCTION_TIER1);
    }

    @Test
    void failingTestsAreRejectedOutright() {
        assertThat(deployment("failing-tests").status()).isEqualTo(DeploymentStatus.REJECTED);
        assertThat(firedRules("failing-tests")).contains(PolicyRules.FAILING_TESTS);
    }

    @Test
    void tierOneProductionWaitsForAHuman() {
        assertThat(deployment("tier1-production").status()).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        assertThat(firedRules("tier1-production")).contains(PolicyRules.PRODUCTION_TIER1);
    }

    @Test
    void fridayEveningScenarioIsScheduledInsideTheFreezeWindow() {
        DeploymentRequest d = deployment("friday-evening");
        ZonedDateTime local = d.scheduledFor().atZone(ZoneId.of("Asia/Kolkata"));

        assertThat(local.getDayOfWeek()).isEqualTo(DayOfWeek.FRIDAY);
        assertThat(local.toLocalTime()).isEqualTo(LocalTime.of(17, 30));
        assertThat(d.scheduledFor()).isAfter(Instant.now());
        assertThat(d.status()).isEqualTo(DeploymentStatus.AWAITING_APPROVAL);
        assertThat(firedRules("friday-evening")).contains(PolicyRules.FREEZE_WINDOW);
    }

    @Test
    void riskyPaymentsContextShowsTheSensitivePathsAndIncident() {
        DeploymentRequest d = deployment("risky-payments");

        assertThat(d.context().diff().touches(SensitiveArea.PAYMENTS)).isTrue();
        assertThat(d.context().diff().touches(SensitiveArea.MIGRATIONS)).isTrue();
        assertThat(d.context().serviceInfo().tier()).isEqualTo(1);
        assertThat(d.context().recentIncidents()).hasSize(1);
    }
}
