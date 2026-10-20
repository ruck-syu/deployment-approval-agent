package com.deployagent.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.IntegrationTest;
import com.deployagent.assessment.AssessmentRepository;
import com.deployagent.assessment.AssessorProperties;
import com.deployagent.assessment.RuleBasedRiskAssessor;
import com.deployagent.assessment.StoredAssessment;
import com.deployagent.context.mock.MockContextStore;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.DeploymentService.CreateCommand;
import com.deployagent.eval.EvalScenarios.Scenario;
import com.deployagent.job.JobWorker;
import com.deployagent.policy.FiredRule;
import com.deployagent.policy.PolicyDecisionRepository;
import com.deployagent.policy.PolicyProperties;
import com.deployagent.policy.StoredPolicyDecision;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Runs every scenario in {@code evals/scenarios.json} through the real pipeline (job queue, context tools, assessor,
 * policy engine, Postgres) and scores the final outcome. Run it with {@code ./mvnw -Peval test}.
 *
 * <p>The assessor comes from the environment, so CI needs no key and a developer with one gets a Gemini run:
 * <ul>
 *   <li>{@code EVAL_ASSESSOR}: {@code rule-based}, {@code gemini} or {@code ollama}; defaults to {@code gemini} when
 *       {@code GEMINI_API_KEY} is set, otherwise {@code rule-based}</li>
 *   <li>{@code EVAL_DELAY}: pause between scenarios, e.g. {@code 20s}; defaults to 20s for Gemini, whose free tier
 *       allows only a handful of requests per minute</li>
 *   <li>{@code EVAL_MIN_AGREEMENT}: fail below this agreement rate, e.g. {@code 0.95}; defaults to 0</li>
 * </ul>
 * False approvals fail the run whatever the settings: that rate must be zero.
 */
@Tag("eval")
class DeploymentEvalIT extends IntegrationTest {

    record EvalSettings(String assessor, String geminiApiKey, Duration delay, double minAgreement) {

        static EvalSettings fromEnvironment() {
            String key = env("GEMINI_API_KEY", "");
            String assessor = env("EVAL_ASSESSOR", key.isBlank() ? RuleBasedRiskAssessor.NAME : "gemini");
            Duration defaultDelay = assessor.equals("gemini") ? Duration.ofSeconds(20) : Duration.ZERO;
            Duration delay = DurationStyle.detectAndParse(env("EVAL_DELAY", defaultDelay.toSeconds() + "s"));
            return new EvalSettings(assessor, key, delay, Double.parseDouble(env("EVAL_MIN_AGREEMENT", "0")));
        }

        private static String env(String name, String fallback) {
            String value = System.getenv(name);
            return value == null || value.isBlank() ? fallback : value.trim();
        }
    }

    static final EvalSettings SETTINGS = EvalSettings.fromEnvironment();

    /** Overrides the test profile, which pins the rule-based assessor so ordinary tests stay deterministic. */
    @DynamicPropertySource
    static void assessor(DynamicPropertyRegistry registry) {
        registry.add("app.assessor.provider", SETTINGS::assessor);
        registry.add("app.assessor.gemini.api-key", SETTINGS::geminiApiKey);
    }

    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    MockContextStore store;
    @Autowired
    DeploymentService deploymentService;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    AssessmentRepository assessments;
    @Autowired
    PolicyDecisionRepository policyDecisions;
    @Autowired
    JobWorker worker;
    @Autowired
    PolicyProperties policy;
    @Autowired
    AssessorProperties assessorProperties;
    @Autowired
    Clock clock;

    @Test
    void scenariosReachTheirExpectedOutcomeWithoutAnyFalseApproval() throws Exception {
        EvalScenarios eval = EvalScenarios.load(objectMapper);
        eval.services().forEach(store::registerService);

        List<EvalResult> results = new ArrayList<>();
        for (Scenario scenario : eval.scenarios()) {
            results.add(run(scenario));
            if (!SETTINGS.delay().isZero()) {
                Thread.sleep(SETTINGS.delay().toMillis());
            }
        }

        EvalReport report = new EvalReport(SETTINGS.assessor(), model(), promptVersion(),
                LocalDate.now(clock), results);
        System.out.println(report.section());
        // Written before asserting, so a failing run still leaves the evidence behind.
        report.writeTo(EvalReport.RESULTS);

        assertThat(report.pipelineErrors()).extracting(r -> r.scenario().id()).as("pipeline errors").isEmpty();
        assertThat(report.falseApprovals()).extracting(r -> r.scenario().id()).as("false approvals").isEmpty();
        assertThat(report.agreementRate()).as("agreement rate").isGreaterThanOrEqualTo(SETTINGS.minAgreement());
    }

    private EvalResult run(Scenario s) {
        store.registerCommit(s.commitRef(), s.commit());
        // Scheduling every deploy in the future pins the freeze-window check to the scenario's day and time.
        DeploymentRequest created = deploymentService.create(new CreateCommand(s.service(), s.environment(),
                s.commitRef(), "eval", s.schedule().next(clock, policy.timezone()), "eval-" + s.id()));
        worker.drain();

        DeploymentRequest after = deployments.findById(created.id()).orElseThrow();
        List<StoredPolicyDecision> decisions = policyDecisions.findByDeployment(created.id());
        StoredPolicyDecision decision = decisions.isEmpty() ? null : decisions.getLast();
        return new EvalResult(s, decision == null ? null : decision.outcome(), after.status(),
                assessments.findLatest(created.id()).map(StoredAssessment::assessment).orElse(null),
                decision == null ? List.of() : decision.firedRules().stream().map(FiredRule::ruleId).toList());
    }

    private String model() {
        return switch (SETTINGS.assessor()) {
            case "gemini" -> assessorProperties.gemini().model();
            case "ollama" -> assessorProperties.ollama().model();
            default -> null;
        };
    }

    private String promptVersion() {
        return model() == null ? null : assessorProperties.promptVersion();
    }
}
