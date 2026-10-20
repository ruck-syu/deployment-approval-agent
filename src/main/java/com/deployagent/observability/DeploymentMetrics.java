package com.deployagent.observability;

import com.deployagent.approval.HumanDecision;
import com.deployagent.assessment.AssessmentMetadata;
import com.deployagent.assessment.FallbackReason;
import com.deployagent.policy.PolicyOutcome;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * All application metrics in one place, so the names and tags are easy to find and stay consistent.
 * Served at {@code /actuator/prometheus}; Prometheus derives rates from the counters. Tags are low-cardinality
 * enums and provider names only, never deployment ids or services.
 */
@Component
public class DeploymentMetrics {

    private final MeterRegistry registry;
    private final Map<PolicyOutcome, AtomicLong> outcomes = new EnumMap<>(PolicyOutcome.class);
    private final AtomicLong totalDecisions = new AtomicLong();

    public DeploymentMetrics(MeterRegistry registry) {
        this.registry = registry;
        // The hosted demo has no Prometheus, so also expose the auto-approve / human / reject split directly
        // (since process start) at /actuator/metrics/deployagent.policy.decisions.ratio.
        for (PolicyOutcome outcome : PolicyOutcome.values()) {
            AtomicLong count = new AtomicLong();
            outcomes.put(outcome, count);
            Gauge.builder("deployagent.policy.decisions.ratio", () -> ratio(count.get()))
                    .description("Share of policy decisions with this outcome since the process started")
                    .tag("outcome", outcome.name())
                    .register(registry);
        }
    }

    /**
     * An automated decision was committed.
     *
     * @param latency from the request (or the approver's question, for a re-assessment) to the policy decision
     */
    public void policyDecision(PolicyOutcome outcome, AssessmentMetadata assessment, Duration latency) {
        registry.counter("deployagent.policy.decisions", "outcome", outcome.name()).increment();
        registry.counter("deployagent.assessments", "assessor", assessment.assessor(),
                "fallback", String.valueOf(assessment.fallbackUsed())).increment();
        timer("deployagent.decision.latency", "Time from request to automated policy decision",
                Duration.ofHours(1)).tag("outcome", outcome.name()).register(registry).record(latency);
        outcomes.get(outcome).incrementAndGet();
        totalDecisions.incrementAndGet();
    }

    /** One attempt at an LLM assessment, successful or not. {@code outcome} is "success" or a fallback reason. */
    public void llmAttempt(String provider, String outcome, Duration latency, int calls, int inputTokens,
            int outputTokens) {
        timer("deployagent.llm.latency", "Wall time of an LLM assessment, including tool rounds and retries",
                Duration.ofMinutes(2)).tags("provider", provider, "outcome", outcome).register(registry)
                .record(latency);
        registry.counter("deployagent.llm.calls", "provider", provider).increment(calls);
        registry.counter("deployagent.llm.tokens", "provider", provider, "type", "input").increment(inputTokens);
        registry.counter("deployagent.llm.tokens", "provider", provider, "type", "output").increment(outputTokens);
    }

    public void fallback(String provider, FallbackReason reason) {
        registry.counter("deployagent.assessor.fallbacks", "provider", provider, "reason", reason.name())
                .increment();
    }

    /** @param waited how long the approval task was open before this decision */
    public void humanDecision(HumanDecision.Action action, Duration waited) {
        registry.counter("deployagent.human.decisions", "action", action.name()).increment();
        timer("deployagent.approval.wait", "Time an approval task waited for a human decision", Duration.ofDays(1))
                .tag("action", action.name()).register(registry).record(waited);
    }

    public void escalation() {
        registry.counter("deployagent.approval.escalations").increment();
    }

    public void rateLimited() {
        registry.counter("deployagent.http.rate.limited").increment();
    }

    private double ratio(long count) {
        long total = totalDecisions.get();
        return total == 0 ? 0.0 : (double) count / total;
    }

    private static Timer.Builder timer(String name, String description, Duration max) {
        return Timer.builder(name)
                .description(description)
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofMillis(5))
                .maximumExpectedValue(max);
    }
}
