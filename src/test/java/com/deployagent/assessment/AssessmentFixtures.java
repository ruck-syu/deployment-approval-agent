package com.deployagent.assessment;

import com.deployagent.context.ContextSnapshot;
import com.deployagent.context.DiffSummary;
import com.deployagent.context.FileChange;
import com.deployagent.context.Incident;
import com.deployagent.context.ServiceInfo;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Builders for assessor unit tests; defaults describe a small, well-tested change to a tier-3 service. */
public final class AssessmentFixtures {

    public static final Instant NOW = Instant.parse("2026-03-10T06:00:00Z");

    private AssessmentFixtures() {
    }

    public static DeploymentRequest deployment(String service, Environment env) {
        return new DeploymentRequest(UUID.randomUUID(), service, env, "abc123", "test", NOW,
                DeploymentStatus.ASSESSING, "trace-1", null, 0, NOW, NOW);
    }

    public static DiffSummary smallDiff() {
        return DiffSummary.fromChanges(List.of(new FileChange("src/main/java/com/acme/App.java", 10, 2)), "test");
    }

    /** 420 lines touching payments code and a migration, like the seeded risky-payments scenario. */
    public static DiffSummary paymentsMigrationDiff() {
        return DiffSummary.fromChanges(List.of(
                new FileChange("src/main/java/com/acme/payments/refund/RefundService.java", 200, 40),
                new FileChange("src/main/resources/db/migration/V57__refund_key.sql", 150, 30)), "test");
    }

    public static DiffSummary broadDiff(int files, int linesPerFile) {
        List<FileChange> changes = new ArrayList<>();
        for (int i = 0; i < files; i++) {
            changes.add(new FileChange("src/main/java/com/acme/stock/Module" + i + ".java", linesPerFile, 0));
        }
        return DiffSummary.fromChanges(changes, "test");
    }

    public static TestResults passing() {
        return new TestResults(true, 100, 0, 0, 0.2);
    }

    public static Incident incident(String id, String severity) {
        return new Incident(id, severity, "Synthetic incident " + id, NOW.minusSeconds(86_400));
    }

    public static ContextSnapshot context(String service, int tier, DiffSummary diff, TestResults tests,
            List<Incident> incidents) {
        return new ContextSnapshot(diff, tests, incidents, new ServiceInfo(service, tier, true), NOW);
    }

    public static AssessmentRequest request(Environment env, int tier, DiffSummary diff, TestResults tests,
            List<Incident> incidents, String... questions) {
        DeploymentRequest d = deployment("svc", env);
        return new AssessmentRequest(d, context("svc", tier, diff, tests, incidents), List.of(questions), null);
    }

    public static AssessmentRequest safeRequest(String... questions) {
        return request(Environment.DEV, 3, smallDiff(), passing(), List.of(), questions);
    }

    public static AssessmentRequest riskyPaymentsRequest() {
        return request(Environment.STAGING, 1, paymentsMigrationDiff(), new TestResults(true, 600, 0, 4, -1.8),
                List.of(incident("INC-1", "SEV2")));
    }
}
