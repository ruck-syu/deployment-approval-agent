package com.deployagent.policy;

/** Ordered from least to most restrictive; the engine's result is the most restrictive outcome any rule produced. */
public enum PolicyOutcome {
    AUTO_APPROVE,
    NEEDS_HUMAN,
    REJECT;

    public PolicyOutcome mostRestrictive(PolicyOutcome other) {
        return this.ordinal() >= other.ordinal() ? this : other;
    }
}
