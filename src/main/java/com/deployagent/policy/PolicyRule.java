package com.deployagent.policy;

import java.util.Optional;

/**
 * A deterministic rule. Rules can only push the outcome towards NEEDS_HUMAN or REJECT;
 * auto-approval is what remains when no rule fires.
 */
public interface PolicyRule {

    String id();

    Optional<FiredRule> evaluate(PolicyInput input);
}
