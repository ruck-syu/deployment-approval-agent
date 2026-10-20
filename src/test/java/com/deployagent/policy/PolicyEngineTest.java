package com.deployagent.policy;

import static com.deployagent.policy.PolicyRules.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.deployagent.TestDeployments;
import com.deployagent.assessment.RiskLevel;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.Environment;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PolicyEngineTest {

    private final PolicyEngine engine = new PolicyEngine(PolicyProperties.defaults());

    private static final List<String> RULES = List.of(FAILING_TESTS, PRODUCTION_TIER1, RISK_THRESHOLD,
            LOW_CONFIDENCE, FREEZE_WINDOW, HUMAN_ALREADY_INVOLVED);

    /** All 64 on/off combinations of the six rule triggers. */
    static Stream<Arguments> everyCombination() {
        return IntStream.range(0, 1 << RULES.size()).mapToObj(mask -> {
            Set<String> triggered = new HashSet<>();
            for (int i = 0; i < RULES.size(); i++) {
                if ((mask & (1 << i)) != 0) {
                    triggered.add(RULES.get(i));
                }
            }
            return Arguments.of(triggered);
        });
    }

    static PolicyInput inputTriggering(Set<String> triggered) {
        boolean prodTier1 = triggered.contains(PRODUCTION_TIER1);
        boolean risky = triggered.contains(RISK_THRESHOLD);
        return new PolicyInput(
                prodTier1 ? Environment.PRODUCTION : Environment.STAGING,
                prodTier1 ? 1 : 2,
                triggered.contains(FAILING_TESTS) ? new TestResults(true, 98, 2, 0, -1.0)
                        : new TestResults(true, 100, 0, 0, 0.5),
                risky ? 0.82 : 0.21,
                risky ? RiskLevel.HIGH : RiskLevel.LOW,
                triggered.contains(LOW_CONFIDENCE) ? 0.35 : 0.88,
                triggered.contains(FREEZE_WINDOW) ? TestDeployments.FRIDAY_EVENING : TestDeployments.SAFE_SLOT,
                triggered.contains(HUMAN_ALREADY_INVOLVED));
    }

    @ParameterizedTest(name = "triggers {0}")
    @MethodSource("everyCombination")
    void outcomeIsTheMostRestrictiveFiredRule(Set<String> triggered) {
        PolicyDecision decision = engine.evaluate(inputTriggering(triggered));

        // Expected outcome derived independently of PolicyOutcome#mostRestrictive.
        PolicyOutcome expected = triggered.contains(FAILING_TESTS) ? PolicyOutcome.REJECT
                : triggered.isEmpty() ? PolicyOutcome.AUTO_APPROVE
                : PolicyOutcome.NEEDS_HUMAN;
        assertThat(decision.outcome()).isEqualTo(expected);
        // Every triggered rule is recorded, not just the first one: nothing short-circuits.
        assertThat(decision.firedRules()).extracting(FiredRule::ruleId).containsExactlyInAnyOrderElementsOf(triggered);
        assertThat(decision.evaluatedRules()).containsExactlyElementsOf(RULES);
    }

    @Test
    void autoApproveOnlyWhenNothingFired() {
        PolicyDecision decision = engine.evaluate(inputTriggering(Set.of()));
        assertThat(decision.outcome()).isEqualTo(PolicyOutcome.AUTO_APPROVE);
        assertThat(decision.firedRules()).isEmpty();
    }

    @Test
    void aConfidentLowRiskAssessmentCannotOverrideARule() {
        // The model says "trivially safe, fully confident"; the tier-1 production rule still applies.
        PolicyInput input = new PolicyInput(Environment.PRODUCTION, 1, new TestResults(true, 10, 0, 0, 0.0),
                0.0, RiskLevel.LOW, 1.0, TestDeployments.SAFE_SLOT, false);
        assertThat(engine.evaluate(input).outcome()).isEqualTo(PolicyOutcome.NEEDS_HUMAN);
    }

    @Test
    void disabledRulesAreNeitherEvaluatedNorFired() {
        PolicyEngine relaxed = new PolicyEngine(new PolicyProperties(0.5, 0.6, ZoneId.of("Asia/Kolkata"), null,
                Set.of(FREEZE_WINDOW)));

        PolicyDecision decision = relaxed.evaluate(inputTriggering(Set.of(FREEZE_WINDOW)));

        assertThat(decision.outcome()).isEqualTo(PolicyOutcome.AUTO_APPROVE);
        assertThat(decision.evaluatedRules()).doesNotContain(FREEZE_WINDOW).hasSize(RULES.size() - 1);
    }

    @Test
    void thresholdsAreConfigurable() {
        PolicyEngine strict = new PolicyEngine(new PolicyProperties(0.1, 0.95, ZoneId.of("Asia/Kolkata"), null,
                Set.of()));

        PolicyDecision decision = strict.evaluate(inputTriggering(Set.of()));

        assertThat(decision.firedRules()).extracting(FiredRule::ruleId)
                .containsExactlyInAnyOrder(RISK_THRESHOLD, LOW_CONFIDENCE);
    }

    @Test
    void thresholdsOutsideUnitIntervalAreRejectedAtStartup() {
        assertThatThrownBy(() -> new PolicyProperties(1.5, 0.6, ZoneId.of("UTC"), null, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void configSnapshotRecordsWhatWasInEffect() {
        var snapshot = engine.configSnapshot();
        assertThat(snapshot).containsEntry("riskThreshold", 0.5).containsEntry("confidenceThreshold", 0.6)
                .containsEntry("timezone", "Asia/Kolkata");
        assertThat(new ArrayList<>((List<?>) snapshot.get("rules"))).hasSize(RULES.size());
    }

    @Test
    void outcomeOrderingIsMostRestrictiveWins() {
        assertThat(PolicyOutcome.AUTO_APPROVE.mostRestrictive(PolicyOutcome.NEEDS_HUMAN))
                .isEqualTo(PolicyOutcome.NEEDS_HUMAN);
        assertThat(PolicyOutcome.REJECT.mostRestrictive(PolicyOutcome.NEEDS_HUMAN)).isEqualTo(PolicyOutcome.REJECT);
        assertThat(PolicyOutcome.NEEDS_HUMAN.mostRestrictive(PolicyOutcome.AUTO_APPROVE))
                .isEqualTo(PolicyOutcome.NEEDS_HUMAN);
    }
}
