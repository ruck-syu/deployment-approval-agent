package com.deployagent.policy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * Deterministic decision maker. Every enabled rule is evaluated and recorded; the outcome is the most
 * restrictive effect among the rules that fired, or AUTO_APPROVE when none did.
 */
@Component
public class PolicyEngine {

    private final PolicyProperties properties;
    private final List<PolicyRule> rules;

    public PolicyEngine(PolicyProperties properties) {
        this.properties = properties;
        this.rules = Stream.of(
                        PolicyRules.failingTests(),
                        PolicyRules.productionTier1(),
                        PolicyRules.riskThreshold(properties.riskThreshold()),
                        PolicyRules.lowConfidence(properties.confidenceThreshold()),
                        PolicyRules.freezeWindow(properties),
                        PolicyRules.humanAlreadyInvolved())
                .filter(r -> !properties.disabledRules().contains(r.id()))
                .toList();
    }

    public PolicyDecision evaluate(PolicyInput input) {
        List<FiredRule> fired = new ArrayList<>();
        PolicyOutcome outcome = PolicyOutcome.AUTO_APPROVE;
        for (PolicyRule rule : rules) {
            var result = rule.evaluate(input);
            if (result.isPresent()) {
                fired.add(result.get());
                outcome = outcome.mostRestrictive(result.get().effect());
            }
        }
        return new PolicyDecision(outcome, fired, rules.stream().map(PolicyRule::id).toList());
    }

    /** Snapshot of the thresholds stored with each decision. */
    public Map<String, Object> configSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("riskThreshold", properties.riskThreshold());
        snapshot.put("confidenceThreshold", properties.confidenceThreshold());
        snapshot.put("timezone", properties.timezone().getId());
        snapshot.put("freezeWindows", properties.freezeWindows().stream().map(Object::toString).toList());
        snapshot.put("rules", rules.stream().map(PolicyRule::id).toList());
        return snapshot;
    }
}
