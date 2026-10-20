package com.deployagent.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ContextGathererTest {

    static final Instant NOW = Instant.parse("2026-03-10T06:00:00Z");
    static final DeploymentRequest DEPLOYMENT = new DeploymentRequest(UUID.randomUUID(), "orders-api",
            Environment.PRODUCTION, "abc", "test", NOW, DeploymentStatus.GATHERING_CONTEXT, "trace", null, 0, NOW, NOW);

    final AuditLog audit = mock(AuditLog.class);
    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> auditedCalls() {
        ArgumentCaptor<Object> payloads = ArgumentCaptor.forClass(Object.class);
        verify(audit, times(4)).record(eq(DEPLOYMENT.id()), eq(AuditEventType.TOOL_CALLED),
                eq(AuditLog.CONTEXT_GATHERER), payloads.capture());
        return payloads.getAllValues().stream().map(p -> (Map<String, Object>) p).toList();
    }

    @Test
    void gathersEveryToolAndAuditsEachCall() {
        DiffSummary diff = DiffSummary.fromChanges(List.of(new FileChange("README.md", 3, 1)), "test");
        TestResults tests = new TestResults(true, 10, 0, 0, 0.0);
        Incident incident = new Incident("I-1", "SEV3", "blip", NOW);
        ContextGatherer gatherer = new ContextGatherer(d -> diff, d -> tests, s -> List.of(incident),
                s -> new ServiceInfo(s, 2, true), audit, clock);

        ContextSnapshot snapshot = gatherer.gather(DEPLOYMENT);

        assertThat(snapshot).isEqualTo(new ContextSnapshot(diff, tests, List.of(incident),
                new ServiceInfo("orders-api", 2, true), NOW));
        assertThat(auditedCalls()).extracting(p -> p.get("tool"))
                .containsExactly("getDiff", "getTestResults", "getRecentIncidents", "getServiceTier");
        assertThat(auditedCalls()).allSatisfy(p -> {
            assertThat(p.get("ok")).isEqualTo(true);
            assertThat(p).containsKeys("argument", "result", "durationMs");
        });
    }

    @Test
    void failingToolsDegradeToUnknownInsteadOfFailingTheDeployment() {
        ContextGatherer gatherer = new ContextGatherer(
                d -> {
                    throw new IllegalStateException("GitHub is down");
                },
                d -> null,
                s -> {
                    throw new RuntimeException("timeout");
                },
                s -> {
                    throw new RuntimeException("catalog offline");
                },
                audit, clock);

        ContextSnapshot snapshot = gatherer.gather(DEPLOYMENT);

        assertThat(snapshot.diff().available()).isFalse();
        assertThat(snapshot.tests().available()).isFalse();
        assertThat(snapshot.recentIncidents()).isEmpty();
        // The strictest tier, so a broken catalog can't make a service look safe.
        assertThat(snapshot.serviceInfo()).isEqualTo(new ServiceInfo("orders-api", 1, false));
        assertThat(auditedCalls()).allSatisfy(p -> {
            assertThat(p.get("ok")).isEqualTo(false);
            assertThat(p.get("error")).asString().isNotBlank();
        });
        assertThat(auditedCalls().getFirst().get("error")).asString().contains("GitHub is down");
        verify(audit, times(4)).record(any(), any(), any(), any());
    }
}
