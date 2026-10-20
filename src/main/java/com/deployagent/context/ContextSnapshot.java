package com.deployagent.context;

import java.time.Instant;
import java.util.List;

/**
 * Everything the context tools returned for one deployment, persisted on the request.
 * The policy engine evaluates these facts directly; the LLM is shown the same facts through tool calls.
 */
public record ContextSnapshot(
        DiffSummary diff,
        TestResults tests,
        List<Incident> recentIncidents,
        ServiceInfo serviceInfo,
        Instant gatheredAt) {
}
