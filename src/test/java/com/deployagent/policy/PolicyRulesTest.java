package com.deployagent.policy;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.TestDeployments;
import com.deployagent.assessment.RiskLevel;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.Environment;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PolicyRulesTest {

    /** Inputs that trigger no rule; each test changes one thing. */
    static PolicyInputBuilder safe() {
        return new PolicyInputBuilder()
                .environment(Environment.STAGING)
                .serviceTier(2)
                .tests(new TestResults(true, 120, 0, 1, 0.4))
                .risk(0.2, RiskLevel.LOW)
                .confidence(0.9)
                .scheduledFor(TestDeployments.SAFE_SLOT)
                .humanAlreadyInvolved(false);
    }

    @Nested
    class FailingTests {
        PolicyRule rule = PolicyRules.failingTests();

        @Test
        void rejectsWhenAnyTestFails() {
            var fired = rule.evaluate(safe().tests(new TestResults(true, 119, 1, 0, 0.0)).build());
            assertThat(fired).hasValueSatisfying(f -> {
                assertThat(f.effect()).isEqualTo(PolicyOutcome.REJECT);
                assertThat(f.reason()).contains("1 failing");
            });
        }

        @Test
        void passingTestsDoNotFire() {
            assertThat(rule.evaluate(safe().build())).isEmpty();
        }

        @Test
        void missingTestResultsAreNotTreatedAsFailures() {
            // "No run found" lowers assessment confidence instead; it is not evidence of a failure.
            assertThat(rule.evaluate(safe().tests(TestResults.unavailable()).build())).isEmpty();
        }
    }

    @Nested
    class ProductionTier1 {
        PolicyRule rule = PolicyRules.productionTier1();

        @ParameterizedTest(name = "{0} tier {1} -> fires={2}")
        @CsvSource({
                "PRODUCTION, 1, true",
                "PRODUCTION, 2, false",
                "PRODUCTION, 3, false",
                "STAGING, 1, false",
                "DEV, 1, false"})
        void onlyProductionTier1(Environment env, int tier, boolean fires) {
            var fired = rule.evaluate(safe().environment(env).serviceTier(tier).build());
            assertThat(fired.isPresent()).isEqualTo(fires);
            fired.ifPresent(f -> assertThat(f.effect()).isEqualTo(PolicyOutcome.NEEDS_HUMAN));
        }
    }

    @Nested
    class RiskThreshold {
        PolicyRule rule = PolicyRules.riskThreshold(0.5);

        @ParameterizedTest(name = "score {0} level {1} -> fires={2}")
        @CsvSource({
                "0.0, LOW, false",
                "0.5, MEDIUM, false",
                "0.501, MEDIUM, true",
                "0.95, HIGH, true",
                // The model may rate HIGH with a middling score; it is allowed to raise the bar.
                "0.3, HIGH, true"})
        void firesAboveThresholdOrOnHighLevel(double score, RiskLevel level, boolean fires) {
            var fired = rule.evaluate(safe().risk(score, level).build());
            assertThat(fired.isPresent()).isEqualTo(fires);
            fired.ifPresent(f -> assertThat(f.effect()).isEqualTo(PolicyOutcome.NEEDS_HUMAN));
        }

        @Test
        void lowLevelCannotCancelAHighScore() {
            assertThat(rule.evaluate(safe().risk(0.8, RiskLevel.LOW).build())).isPresent();
        }
    }

    @Nested
    class LowConfidence {
        PolicyRule rule = PolicyRules.lowConfidence(0.6);

        @ParameterizedTest(name = "confidence {0} -> fires={1}")
        @CsvSource({"0.0, true", "0.599, true", "0.6, false", "1.0, false"})
        void firesStrictlyBelowThreshold(double confidence, boolean fires) {
            assertThat(rule.evaluate(safe().confidence(confidence).build()).isPresent()).isEqualTo(fires);
        }
    }

    @Nested
    class FreezeWindow {
        PolicyRule rule = PolicyRules.freezeWindow(PolicyProperties.defaults());

        @ParameterizedTest(name = "{0} -> fires={1}")
        @CsvSource({
                // Instants are UTC; IST is UTC+05:30. 2026-01-09 is a Friday.
                "2026-01-09T10:29:00Z, false",  // Fri 15:59 IST
                "2026-01-09T10:30:00Z, true",   // Fri 16:00 IST
                "2026-01-09T18:29:59Z, true",   // Fri 23:59:59 IST
                "2026-01-09T18:30:00Z, false",  // Sat 00:00 IST
                "2026-01-08T12:00:00Z, false",  // Thu 17:30 IST
                "2026-01-09T05:30:00Z, false",  // Fri 11:00 IST
                // Friday 22:00 UTC is already Saturday in IST: the window is judged in the configured zone.
                "2026-01-09T22:00:00Z, false",
                // Thursday 23:00 UTC is Friday 04:30 IST, before the window opens.
                "2026-01-08T23:00:00Z, false"})
        void judgedInIndianStandardTime(Instant scheduledFor, boolean fires) {
            assertThat(rule.evaluate(safe().scheduledFor(scheduledFor).build()).isPresent()).isEqualTo(fires);
        }

        @Test
        void reasonNamesTheLocalTimeAndWindow() {
            var fired = rule.evaluate(safe().scheduledFor(TestDeployments.FRIDAY_EVENING).build());
            assertThat(fired).hasValueSatisfying(f -> assertThat(f.reason())
                    .contains("FRIDAY 17:30")
                    .contains("Asia/Kolkata"));
        }

        @Test
        void supportsCustomWindowsWithAnEndTime() {
            var props = new PolicyProperties(0.5, 0.6, ZoneId.of("UTC"), List.of(
                    new PolicyProperties.FreezeWindow(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(10, 0))),
                    Set.of());
            PolicyRule custom = PolicyRules.freezeWindow(props);
            // 2026-01-05 is a Monday.
            assertThat(custom.evaluate(safe().scheduledFor(Instant.parse("2026-01-05T09:30:00Z")).build())).isPresent();
            assertThat(custom.evaluate(safe().scheduledFor(Instant.parse("2026-01-05T10:00:00Z")).build())).isEmpty();
            assertThat(custom.evaluate(safe().scheduledFor(TestDeployments.FRIDAY_EVENING).build())).isEmpty();
        }
    }

    @Nested
    class HumanAlreadyInvolved {
        PolicyRule rule = PolicyRules.humanAlreadyInvolved();

        @Test
        void firesOnceAnApproverHasEngaged() {
            assertThat(rule.evaluate(safe().humanAlreadyInvolved(true).build()))
                    .hasValueSatisfying(f -> assertThat(f.effect()).isEqualTo(PolicyOutcome.NEEDS_HUMAN));
            assertThat(rule.evaluate(safe().build())).isEmpty();
        }
    }
}
