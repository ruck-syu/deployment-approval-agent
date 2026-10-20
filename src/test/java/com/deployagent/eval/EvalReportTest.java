package com.deployagent.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.assessment.AssessmentMetadata;
import com.deployagent.assessment.FallbackReason;
import com.deployagent.assessment.RiskAssessment;
import com.deployagent.assessment.RiskLevel;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.deployagent.eval.EvalScenarios.Scenario;
import com.deployagent.policy.PolicyOutcome;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvalReportTest {

    private static final LocalDate DATE = LocalDate.of(2026, 10, 20);

    private static Scenario scenario(String id, PolicyOutcome expected) {
        return new Scenario(id, "test", expected, "docs-site", Environment.DEV, null, List.of(), null, "because");
    }

    private static RiskAssessment assessment(FallbackReason fallback) {
        var metadata = new AssessmentMetadata("gemini", fallback == null ? "gemini" : "rule-based", "m", "v1",
                100, 20, fallback == null ? 1 : 0, fallback != null, fallback, 5);
        return new RiskAssessment(0.2, RiskLevel.LOW, List.of("r"), 0.9, null, metadata);
    }

    private static EvalResult result(String id, PolicyOutcome expected, PolicyOutcome actual,
            DeploymentStatus status, FallbackReason fallback) {
        return new EvalResult(scenario(id, expected), actual, status, assessment(fallback), List.of());
    }

    private final List<EvalResult> results = List.of(
            result("a", PolicyOutcome.AUTO_APPROVE, PolicyOutcome.AUTO_APPROVE, DeploymentStatus.DONE, null),
            result("b", PolicyOutcome.AUTO_APPROVE, PolicyOutcome.NEEDS_HUMAN, DeploymentStatus.AWAITING_APPROVAL,
                    null),
            result("c", PolicyOutcome.NEEDS_HUMAN, PolicyOutcome.AUTO_APPROVE, DeploymentStatus.APPROVED,
                    FallbackReason.RATE_LIMITED),
            result("d", PolicyOutcome.REJECT, PolicyOutcome.NEEDS_HUMAN, DeploymentStatus.AWAITING_APPROVAL, null),
            result("e", PolicyOutcome.REJECT, PolicyOutcome.REJECT, DeploymentStatus.DONE, null));

    private final EvalReport report = new EvalReport("gemini", "gemini-x", "v1", DATE, results);

    @Test
    void scoresAgreementAndTheDifferentKindsOfMistake() {
        assertThat(report.agreed()).isEqualTo(2);
        assertThat(report.agreementRate()).isEqualTo(0.4);
        assertThat(report.falseApprovals()).extracting(r -> r.scenario().id()).containsExactly("c");
        assertThat(report.shouldNotAutoApprove()).isEqualTo(3);
        assertThat(report.overEscalations()).extracting(r -> r.scenario().id()).containsExactly("b");
        assertThat(report.missedRejections()).extracting(r -> r.scenario().id()).containsExactly("d");
        assertThat(report.fallbacks()).isEqualTo(1);
        assertThat(report.fallbackReasons()).containsEntry(FallbackReason.RATE_LIMITED, 1L);
    }

    @Test
    void aDecisionThatContradictsTheDeploymentStatusIsAPipelineError() {
        // "e" was rejected by policy but the deployment says DONE.
        assertThat(report.pipelineErrors()).extracting(r -> r.scenario().id()).containsExactly("e");
        var undecided = new EvalResult(scenario("f", PolicyOutcome.REJECT), null, DeploymentStatus.ASSESSING, null,
                List.of());
        assertThat(undecided.pipelineError()).isTrue();
        assertThat(undecided.fallbackUsed()).isFalse();
    }

    @Test
    void sectionShowsTheHeadlineNumbersAndEveryDisagreement() {
        String md = report.section();
        assertThat(md).startsWith("<!-- eval:gemini -->\n## gemini (gemini-x)")
                .contains("| **False approvals** (auto-approved, but expected a human or a rejection) | 1/3 (33.3%) |")
                .contains("| Fallback to the rule-based assessor | 1/5 (20.0%) (RATE_LIMITED: 1) |")
                .contains("| LLM calls / input tokens / output tokens | 4 / 500 / 100 |")
                .contains("| `b` | AUTO_APPROVE | NEEDS_HUMAN |")
                .endsWith("<!-- /eval:gemini -->\n");
    }

    @Test
    void mergeReplacesOnlyThisAssessorsSection() {
        var ruleBased = new EvalReport("rule-based", null, null, DATE, results.subList(0, 1));
        String first = ruleBased.merge("");
        assertThat(first).startsWith("# Eval results").contains("## rule-based\n");

        String both = report.merge(first);
        assertThat(both).contains(ruleBased.section()).contains(report.section());

        var rerun = new EvalReport("gemini", "gemini-y", "v1", DATE, results);
        String replaced = rerun.merge(both);
        assertThat(replaced).contains(ruleBased.section()).contains("## gemini (gemini-y)")
                .doesNotContain("gemini-x");
        assertThat(rerun.merge(replaced)).isEqualTo(replaced);
    }
}
