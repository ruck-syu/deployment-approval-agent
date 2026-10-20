package com.deployagent.assessment;

import static com.deployagent.assessment.AssessmentFixtures.broadDiff;
import static com.deployagent.assessment.AssessmentFixtures.deployment;
import static com.deployagent.assessment.AssessmentFixtures.incident;
import static com.deployagent.assessment.AssessmentFixtures.passing;
import static com.deployagent.assessment.AssessmentFixtures.request;
import static com.deployagent.assessment.AssessmentFixtures.smallDiff;
import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.context.ContextSnapshot;
import com.deployagent.context.DiffSummary;
import com.deployagent.context.FileChange;
import com.deployagent.context.ServiceInfo;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.Environment;
import java.util.List;
import org.junit.jupiter.api.Test;

class RuleBasedRiskAssessorTest {

    final RuleBasedRiskAssessor assessor = new RuleBasedRiskAssessor();

    @Test
    void smallTestedChangeToATierThreeServiceIsLowRiskAndConfident() {
        RiskAssessment a = assessor.assess(AssessmentFixtures.safeRequest());

        assertThat(a.riskScore()).isEqualTo(0.05);
        assertThat(a.level()).isEqualTo(RiskLevel.LOW);
        assertThat(a.confidence()).isEqualTo(0.9);
        assertThat(a.reasons()).containsExactly("No risk factors found: small change, passing tests, no recent incidents");
        assertThat(a.questionAnswer()).isNull();
        assertThat(a.metadata().assessor()).isEqualTo("rule-based");
        assertThat(a.metadata().fallbackUsed()).isFalse();
        assertThat(a.metadata().llmCalls()).isZero();
    }

    @Test
    void productionAndTierOneEachAddWeight() {
        RiskAssessment a = assessor.assess(request(Environment.PRODUCTION, 1, smallDiff(), passing(), List.of()));

        assertThat(a.riskScore()).isEqualTo(0.35);
        assertThat(a.reasons()).containsExactly("Production deployment", "Tier-1 service");
    }

    @Test
    void paymentsMigrationChangeIsHighRisk() {
        RiskAssessment a = assessor.assess(AssessmentFixtures.riskyPaymentsRequest());

        // 0.05 base + 0.05 staging + 0.15 tier 1 + 0.15 large + 0.2 payments + 0.15 migration + 0.05 coverage
        // + 0.05 one incident
        assertThat(a.riskScore()).isEqualTo(0.85);
        assertThat(a.level()).isEqualTo(RiskLevel.HIGH);
        assertThat(a.confidence()).isEqualTo(0.9);
        assertThat(a.reasons()).anyMatch(r -> r.startsWith("Touches payments code: src/main/java/com/acme/payments"))
                .anyMatch(r -> r.startsWith("Touches migrations code"))
                .contains("Coverage dropped by 1.8 points", "1 incident(s) in the last 30 days: INC-1");
    }

    @Test
    void sevOneIncidentWeighsMoreThanOthers() {
        double sev2 = assessor.assess(request(Environment.DEV, 3, smallDiff(), passing(),
                List.of(incident("A", "SEV2")))).riskScore();
        double sev1 = assessor.assess(request(Environment.DEV, 3, smallDiff(), passing(),
                List.of(incident("A", "SEV1")))).riskScore();

        assertThat(sev2).isEqualTo(0.1);
        assertThat(sev1).isEqualTo(0.2);
    }

    @Test
    void incidentWeightIsCapped() {
        RiskAssessment a = assessor.assess(request(Environment.DEV, 3, smallDiff(), passing(),
                List.of(incident("A", "SEV3"), incident("B", "SEV3"), incident("C", "SEV3"), incident("D", "SEV3"))));

        assertThat(a.riskScore()).isEqualTo(0.2);
    }

    @Test
    void failingTestsRaiseRisk() {
        RiskAssessment a = assessor.assess(request(Environment.DEV, 3, smallDiff(),
                new TestResults(true, 90, 3, 0, 0.0), List.of()));

        assertThat(a.riskScore()).isEqualTo(0.35);
        assertThat(a.reasons()).contains("3 failing test(s)");
    }

    @Test
    void missingEvidenceLowersConfidenceBelowThePolicyThreshold() {
        RiskAssessment a = assessor.assess(request(Environment.DEV, 3, DiffSummary.unavailable("test"),
                TestResults.unavailable(), List.of()));

        assertThat(a.confidence()).isEqualTo(0.2);
        assertThat(a.riskScore()).isEqualTo(0.25);
        assertThat(a.reasons()).hasSize(2).allMatch(r -> r.endsWith("(lowers confidence)"));
    }

    @Test
    void eitherPieceOfMissingEvidenceAloneIsEnoughToNeedAHuman() {
        double noDiff = assessor.assess(request(Environment.PRODUCTION, 2, DiffSummary.unavailable("test"),
                passing(), List.of())).confidence();
        double noTests = assessor.assess(request(Environment.PRODUCTION, 2, smallDiff(),
                TestResults.unavailable(), List.of())).confidence();

        // Strictly below the default 0.6 confidence threshold.
        assertThat(noDiff).isEqualTo(0.55);
        assertThat(noTests).isEqualTo(0.55);
    }

    @Test
    void sensitiveCodeGoingToProductionAddsWeightOnce() {
        DiffSummary authAndMigration = DiffSummary.fromChanges(List.of(
                new FileChange("src/auth/OAuthClient.java", 40, 5),
                new FileChange("db/migration/V9__add_column.sql", 3, 0)), "test");

        RiskAssessment staging = assessor.assess(request(Environment.STAGING, 2, authAndMigration, passing(),
                List.of()));
        RiskAssessment production = assessor.assess(request(Environment.PRODUCTION, 2, authAndMigration, passing(),
                List.of()));
        RiskAssessment productionPlainCode = assessor.assess(request(Environment.PRODUCTION, 2, smallDiff(), passing(),
                List.of()));

        // 0.05 base + 0.05 tier 2 + 0.2 auth + 0.15 migration, then + 0.05 staging or + 0.15 production + 0.15.
        assertThat(staging.riskScore()).isEqualTo(0.5);
        assertThat(production.riskScore()).isEqualTo(0.75);
        assertThat(production.reasons()).containsOnlyOnce("Sensitive code going to production");
        assertThat(staging.reasons()).doesNotContain("Sensitive code going to production");
        assertThat(productionPlainCode.reasons()).doesNotContain("Sensitive code going to production");
    }

    @Test
    void broadChangeWithPartialTestSignalsIsMediumRiskButNotConfident() {
        RiskAssessment a = assessor.assess(request(Environment.STAGING, 2, broadDiff(45, 34),
                new TestResults(true, 498, 0, 12, null), List.of()));

        // Like the seeded low-confidence scenario: below the 0.5 risk threshold, below the 0.6 confidence threshold.
        assertThat(a.riskScore()).isEqualTo(0.45);
        assertThat(a.level()).isEqualTo(RiskLevel.MEDIUM);
        assertThat(a.confidence()).isEqualTo(0.55);
    }

    @Test
    void unknownServiceIsTreatedAsTierOneWithLessConfidence() {
        var d = deployment("mystery", Environment.DEV);
        var context = new ContextSnapshot(smallDiff(), passing(), List.of(), new ServiceInfo("mystery", 1, false),
                AssessmentFixtures.NOW);

        RiskAssessment a = assessor.assess(new AssessmentRequest(d, context, List.of(), null));

        assertThat(a.riskScore()).isEqualTo(0.25);
        assertThat(a.confidence()).isEqualTo(0.8);
    }

    @Test
    void scoreNeverExceedsOne() {
        DiffSummary everything = DiffSummary.fromChanges(List.of(
                new FileChange("src/payments/Charge.java", 2000, 0),
                new FileChange("src/auth/Login.java", 10, 0),
                new FileChange("db/migration/V1__x.sql", 10, 0)), "test");
        RiskAssessment a = assessor.assess(request(Environment.PRODUCTION, 1, everything,
                new TestResults(true, 1, 5, 0, -5.0),
                List.of(incident("A", "SEV1"), incident("B", "SEV1"), incident("C", "SEV1"))));

        assertThat(a.riskScore()).isEqualTo(1.0);
        assertThat(a.level()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void sameInputGivesTheSameAssessment() {
        AssessmentRequest r = AssessmentFixtures.riskyPaymentsRequest();

        RiskAssessment first = assessor.assess(r);
        RiskAssessment second = assessor.assess(r);

        assertThat(second.riskScore()).isEqualTo(first.riskScore());
        assertThat(second.confidence()).isEqualTo(first.confidence());
        assertThat(second.reasons()).isEqualTo(first.reasons());
    }

    @Test
    void answersQuestionsWithTheRelevantFacts() {
        String tests = assessor.assess(AssessmentFixtures.safeRequest("Did the tests pass?")).questionAnswer();
        String diff = assessor.assess(withQuestion(AssessmentFixtures.riskyPaymentsRequest(),
                "Was the migration rehearsed?")).questionAnswer();
        String anything = assessor.assess(AssessmentFixtures.safeRequest("Why now?")).questionAnswer();

        assertThat(tests).contains("Tests: 100 passed, 0 failed, 0 skipped; coverage change +0.2 points.")
                .doesNotContain("The diff");
        assertThat(diff).contains("The diff changes 2 file(s), +350/-70 lines, sensitive paths:")
                .contains("V57__refund_key.sql (migrations)");
        assertThat(anything).contains("The diff", "Tests:", "No incidents", "tier-3");
    }

    @Test
    void answersTheLatestQuestionOnly() {
        String answer = assessor.assess(AssessmentFixtures.safeRequest("Which files changed?",
                "Any incidents?")).questionAnswer();

        assertThat(answer).contains("No incidents for svc").doesNotContain("The diff");
    }

    private static AssessmentRequest withQuestion(AssessmentRequest r, String question) {
        return new AssessmentRequest(r.deployment(), r.context(), List.of(question), null);
    }
}
