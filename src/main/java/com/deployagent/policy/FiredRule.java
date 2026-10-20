package com.deployagent.policy;

public record FiredRule(String ruleId, PolicyOutcome effect, String reason) {
}
