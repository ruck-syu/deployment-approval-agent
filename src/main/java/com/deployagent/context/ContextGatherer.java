package com.deployagent.context;

import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRequest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Calls every context tool once and audits each call. A failing tool never fails the deployment: its result
 * becomes "unavailable" (or the strictest value), which the assessor and policy treat as missing evidence.
 */
@Component
public class ContextGatherer {

    private static final Logger log = LoggerFactory.getLogger(ContextGatherer.class);

    private final DiffTool diffTool;
    private final TestResultsTool testResultsTool;
    private final IncidentTool incidentTool;
    private final ServiceCatalog serviceCatalog;
    private final AuditLog audit;
    private final Clock clock;

    public ContextGatherer(DiffTool diffTool, TestResultsTool testResultsTool, IncidentTool incidentTool,
            ServiceCatalog serviceCatalog, AuditLog audit, Clock clock) {
        this.diffTool = diffTool;
        this.testResultsTool = testResultsTool;
        this.incidentTool = incidentTool;
        this.serviceCatalog = serviceCatalog;
        this.audit = audit;
        this.clock = clock;
    }

    public ContextSnapshot gather(DeploymentRequest d) {
        String id = d.id().toString();
        DiffSummary diff = call(d, "getDiff", id, () -> diffTool.getDiff(d), DiffSummary.unavailable("error"));
        TestResults tests = call(d, "getTestResults", id, () -> testResultsTool.getTestResults(d),
                TestResults.unavailable());
        List<Incident> incidents = call(d, "getRecentIncidents", d.service(),
                () -> incidentTool.getRecentIncidents(d.service()), List.of());
        ServiceInfo service = call(d, "getServiceTier", d.service(), () -> serviceCatalog.getServiceTier(d.service()),
                new ServiceInfo(d.service(), 1, false));
        return new ContextSnapshot(diff, tests, List.copyOf(incidents), service, clock.instant());
    }

    private <T> T call(DeploymentRequest d, String tool, String argument, Supplier<T> invocation, T fallback) {
        long start = System.nanoTime();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tool", tool);
        payload.put("argument", argument);
        T result;
        try {
            result = invocation.get();
            if (result == null) {
                throw new IllegalStateException(tool + " returned null");
            }
            payload.put("ok", true);
            payload.put("result", result);
        } catch (RuntimeException e) {
            log.warn("Context tool {} failed for {}: {}", tool, d.id(), e.toString());
            result = fallback;
            payload.put("ok", false);
            payload.put("error", e.toString());
            payload.put("result", fallback);
        }
        payload.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        audit.record(d.id(), AuditEventType.TOOL_CALLED, AuditLog.CONTEXT_GATHERER, payload);
        return result;
    }
}
