package com.deployagent.assessment;

public enum RiskLevel {
    LOW,
    MEDIUM,
    HIGH;

    /** Shared banding so the rule-based assessor and tests agree on what a score means. */
    public static RiskLevel fromScore(double score) {
        if (score >= 0.7) {
            return HIGH;
        }
        return score >= 0.4 ? MEDIUM : LOW;
    }
}
