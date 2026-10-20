package com.deployagent.policy;

import com.deployagent.assessment.RiskLevel;
import com.deployagent.deployment.Environment;
import java.time.ZonedDateTime;
import java.util.Optional;

/** The default rule set. Each rule is small and pure so it can be unit-tested in isolation. */
public final class PolicyRules {

    public static final String FAILING_TESTS = "failing-tests";
    public static final String PRODUCTION_TIER1 = "production-tier1";
    public static final String RISK_THRESHOLD = "risk-threshold";
    public static final String LOW_CONFIDENCE = "low-confidence";
    public static final String FREEZE_WINDOW = "freeze-window";
    public static final String HUMAN_ALREADY_INVOLVED = "human-already-involved";

    private PolicyRules() {
    }

    public static PolicyRule failingTests() {
        return rule(FAILING_TESTS, in -> in.tests().hasFailures()
                ? Optional.of(new FiredRule(FAILING_TESTS, PolicyOutcome.REJECT,
                        in.tests().failed() + " failing test(s)"))
                : Optional.empty());
    }

    public static PolicyRule productionTier1() {
        return rule(PRODUCTION_TIER1, in -> in.environment() == Environment.PRODUCTION && in.serviceTier() == 1
                ? Optional.of(new FiredRule(PRODUCTION_TIER1, PolicyOutcome.NEEDS_HUMAN,
                        "Production deploy of a tier-1 service always needs a human"))
                : Optional.empty());
    }

    /**
     * Fires on the score or on a HIGH level, whichever says "risky": a model that reports HIGH with a
     * mid-range score has still raised the bar, and the LLM is allowed to raise it, never lower it.
     */
    public static PolicyRule riskThreshold(double threshold) {
        return rule(RISK_THRESHOLD, in -> {
            if (in.riskScore() > threshold) {
                return Optional.of(new FiredRule(RISK_THRESHOLD, PolicyOutcome.NEEDS_HUMAN,
                        "Risk score %.2f is above %.2f".formatted(in.riskScore(), threshold)));
            }
            if (in.riskLevel() == RiskLevel.HIGH) {
                return Optional.of(new FiredRule(RISK_THRESHOLD, PolicyOutcome.NEEDS_HUMAN,
                        "Assessor rated the risk HIGH"));
            }
            return Optional.empty();
        });
    }

    public static PolicyRule lowConfidence(double threshold) {
        return rule(LOW_CONFIDENCE, in -> in.confidence() < threshold
                ? Optional.of(new FiredRule(LOW_CONFIDENCE, PolicyOutcome.NEEDS_HUMAN,
                        "Assessment confidence %.2f is below %.2f".formatted(in.confidence(), threshold)))
                : Optional.empty());
    }

    public static PolicyRule freezeWindow(PolicyProperties properties) {
        return rule(FREEZE_WINDOW, in -> {
            ZonedDateTime local = in.scheduledFor().atZone(properties.timezone());
            return properties.freezeWindows().stream()
                    .filter(w -> w.contains(local.getDayOfWeek(), local.toLocalTime()))
                    .findFirst()
                    .map(w -> new FiredRule(FREEZE_WINDOW, PolicyOutcome.NEEDS_HUMAN,
                            "Scheduled for %s %s, inside freeze window %s %s".formatted(local.getDayOfWeek(),
                                    local.toLocalTime().withNano(0), w, properties.timezone())));
        });
    }

    /** Once an approver has engaged (e.g. asked a question), a re-assessment must not auto-approve behind their back. */
    public static PolicyRule humanAlreadyInvolved() {
        return rule(HUMAN_ALREADY_INVOLVED, in -> in.humanAlreadyInvolved()
                ? Optional.of(new FiredRule(HUMAN_ALREADY_INVOLVED, PolicyOutcome.NEEDS_HUMAN,
                        "An approver is already reviewing this deployment"))
                : Optional.empty());
    }

    private static PolicyRule rule(String id, java.util.function.Function<PolicyInput, Optional<FiredRule>> body) {
        return new PolicyRule() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public Optional<FiredRule> evaluate(PolicyInput input) {
                return body.apply(input);
            }
        };
    }
}
