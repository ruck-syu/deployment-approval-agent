package com.deployagent.context.mock;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.context.DiffSummary;
import com.deployagent.context.FileChange;
import com.deployagent.context.Incident;
import com.deployagent.context.SensitiveArea;
import com.deployagent.context.ServiceInfo;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.PolicyOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MockContextToolsTest {

    static final Instant NOW = Instant.parse("2026-03-10T06:00:00Z");

    final MockContextStore store = new MockContextStore(new ObjectMapper());
    final MockDiffTool diffTool = new MockDiffTool(store);
    final MockTestResultsTool testsTool = new MockTestResultsTool(store);
    final MockIncidentTool incidentTool = new MockIncidentTool(store, Clock.fixed(NOW, ZoneOffset.UTC));
    final MockServiceCatalog catalog = new MockServiceCatalog(store);

    static DeploymentRequest deployment(String service, String commitRef) {
        return new DeploymentRequest(UUID.randomUUID(), service, Environment.STAGING, commitRef, "test", NOW,
                DeploymentStatus.GATHERING_CONTEXT, "trace", null, 0, NOW, NOW);
    }

    @Test
    void fixturesDefineTheSixDemoScenarios() {
        assertThat(store.scenarios()).extracting(MockContextStore.DemoScenario::key).containsExactly(
                "clearly-safe", "risky-payments", "failing-tests", "tier1-production", "low-confidence",
                "friday-evening");
        assertThat(store.scenarios()).extracting(MockContextStore.DemoScenario::expectedOutcome)
                .containsOnly(PolicyOutcome.AUTO_APPROVE, PolicyOutcome.NEEDS_HUMAN, PolicyOutcome.REJECT);
        // Every scenario must point at real fixtures, not the generated fallback.
        assertThat(store.scenarios()).allSatisfy(s -> {
            assertThat(store.service(s.service())).isPresent();
            assertThat(store.commit(s.commitRef()).files()).noneMatch(f -> f.path().contains("com/acme/app/Feature"));
        });
    }

    @Test
    void paymentsDiffFlagsPaymentAndMigrationPaths() {
        DiffSummary diff = diffTool.getDiff(deployment("payments-api", "demo/payments-api#202"));

        assertThat(diff.available()).isTrue();
        assertThat(diff.source()).isEqualTo("mock");
        assertThat(diff.filesChanged()).isEqualTo(5);
        assertThat(diff.totalLinesChanged()).isEqualTo(420);
        assertThat(diff.touches(SensitiveArea.PAYMENTS)).isTrue();
        assertThat(diff.touches(SensitiveArea.MIGRATIONS)).isTrue();
        assertThat(diff.touches(SensitiveArea.AUTH)).isFalse();
    }

    @Test
    void lowConfidenceScenarioIsBroadWithNoCoverageReport() {
        DeploymentRequest d = deployment("inventory-service", "demo/inventory-service#505");
        DiffSummary diff = diffTool.getDiff(d);
        TestResults tests = testsTool.getTestResults(d);

        assertThat(diff.filesChanged()).isEqualTo(45);
        assertThat(diff.totalLinesChanged()).isEqualTo(1500);
        assertThat(diff.sensitivePaths()).isEmpty();
        assertThat(tests.available()).isTrue();
        assertThat(tests.coverageDelta()).isNull();
    }

    @Test
    void failingTestsScenarioReportsFailures() {
        TestResults tests = testsTool.getTestResults(deployment("search-service", "demo/search-service#303"));
        assertThat(tests.hasFailures()).isTrue();
        assertThat(tests.failed()).isEqualTo(3);
    }

    @Test
    void unknownCommitsGetStableBenignGreenData() {
        DeploymentRequest d = deployment("orders-api", "feature/new-thing");
        DiffSummary first = diffTool.getDiff(d);
        DiffSummary second = diffTool.getDiff(deployment("other", "feature/new-thing"));

        assertThat(first).isEqualTo(second);
        assertThat(first.filesChanged()).isBetween(1, 4);
        assertThat(first.sensitivePaths()).isEmpty();
        assertThat(testsTool.getTestResults(d).hasFailures()).isFalse();
        assertThat(diffTool.getDiff(deployment("orders-api", "something-else"))).isNotEqualTo(first);
    }

    @Test
    void incidentsOlderThanThirtyDaysAreLeftOut() {
        assertThat(incidentTool.getRecentIncidents("checkout-web")).isEmpty(); // its SEV2 was 45 days ago
        List<Incident> payments = incidentTool.getRecentIncidents("payments-api");
        assertThat(payments).singleElement().satisfies(i -> {
            assertThat(i.severity()).isEqualTo("SEV2");
            assertThat(i.occurredAt()).isEqualTo(NOW.minus(Duration.ofDays(12)));
        });
        assertThat(incidentTool.getRecentIncidents("no-such-service")).isEmpty();
    }

    @Test
    void incidentsAreNewestFirst() {
        store.registerService(new MockContextStore.ServiceFixture("flaky", 2, List.of(
                new MockContextStore.IncidentFixture("I-1", "SEV3", "old", 25),
                new MockContextStore.IncidentFixture("I-2", "SEV1", "new", 2))));
        assertThat(incidentTool.getRecentIncidents("flaky")).extracting(Incident::id).containsExactly("I-2", "I-1");
    }

    @Test
    void unknownServicesAreTreatedAsTierOne() {
        assertThat(catalog.getServiceTier("docs-portal")).isEqualTo(new ServiceInfo("docs-portal", 3, true));
        assertThat(catalog.getServiceTier("mystery")).isEqualTo(new ServiceInfo("mystery", 1, false));
    }

    @Test
    void registeredFixturesOverrideGeneratedOnes() {
        store.registerCommit("eval-1", new MockContextStore.CommitFixture(
                List.of(new FileChange("src/auth/LoginController.java", 10, 2)), null));
        DeploymentRequest d = deployment("orders-api", "eval-1");

        assertThat(diffTool.getDiff(d).touches(SensitiveArea.AUTH)).isTrue();
        assertThat(testsTool.getTestResults(d)).isEqualTo(TestResults.unavailable());
    }

    @Test
    void aFixtureWithoutFilesStandsInForAnUnreachableDiffProvider() {
        store.registerCommit("eval-2", new MockContextStore.CommitFixture(null, null));

        assertThat(diffTool.getDiff(deployment("orders-api", "eval-2"))).isEqualTo(DiffSummary.unavailable("mock"));
    }
}
