package com.deployagent.policy;

import java.util.List;

/**
 * @param firedRules     every rule that fired (all rules are evaluated, none short-circuit)
 * @param evaluatedRules ids of all enabled rules, so "nothing fired" is distinguishable from "nothing ran"
 */
public record PolicyDecision(PolicyOutcome outcome, List<FiredRule> firedRules, List<String> evaluatedRules) {

    public PolicyDecision {
        firedRules = List.copyOf(firedRules);
        evaluatedRules = List.copyOf(evaluatedRules);
    }

    public boolean fired(String ruleId) {
        return firedRules.stream().anyMatch(r -> r.ruleId().equals(ruleId));
    }
}
