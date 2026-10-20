package com.deployagent.assessment;

import static com.deployagent.assessment.llm.ScriptedChatModel.call;
import static com.deployagent.assessment.llm.ScriptedChatModel.validJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.deployagent.assessment.llm.FakeLlmAssessor;
import com.deployagent.assessment.llm.ScriptedChatModel;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.observability.DeploymentMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.RateLimitException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GuardedRiskAssessorTest {

    final ScriptedChatModel model = new ScriptedChatModel();
    final AssessmentRepository assessments = mock(AssessmentRepository.class);
    final AuditLog audit = mock(AuditLog.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-03-10T15:00:00Z"), ZoneOffset.UTC);
    final RuleBasedRiskAssessor ruleBased = new RuleBasedRiskAssessor();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private GuardedRiskAssessor guarded(String provider, Duration timeout, int dailyCap, boolean configured) {
        AssessorProperties properties = FakeLlmAssessor.properties(provider, timeout, dailyCap);
        return new GuardedRiskAssessor(properties, ruleBased,
                List.of(new FakeLlmAssessor(model, properties, configured)), assessments, audit,
                new DeploymentMetrics(registry), new ObjectMapper(), clock);
    }

    private GuardedRiskAssessor fake() {
        return guarded(FakeLlmAssessor.NAME, Duration.ofSeconds(5), 100, true);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fallbackPayload() {
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(audit).record(any(), eq(AuditEventType.ASSESSOR_FALLBACK), eq(AuditLog.SYSTEM), payload.capture());
        return (Map<String, Object>) payload.getValue();
    }

    private static void assertFellBack(RiskAssessment a, FallbackReason reason) {
        assertThat(a.metadata().requestedAssessor()).isEqualTo(FakeLlmAssessor.NAME);
        assertThat(a.metadata().assessor()).isEqualTo(RuleBasedRiskAssessor.NAME);
        assertThat(a.metadata().fallbackUsed()).isTrue();
        assertThat(a.metadata().fallbackReason()).isEqualTo(reason);
    }

    @Test
    void ruleBasedProviderIsUsedDirectly() {
        RiskAssessment a = guarded(RuleBasedRiskAssessor.NAME, Duration.ofSeconds(5), 100, true)
                .assess(AssessmentFixtures.safeRequest());

        assertThat(a.metadata().assessor()).isEqualTo(RuleBasedRiskAssessor.NAME);
        assertThat(a.metadata().fallbackUsed()).isFalse();
        assertThat(model.requests).isEmpty();
    }

    @Test
    void unknownProviderFailsAtStartup() {
        assertThatThrownBy(() -> guarded("gpt-9", Duration.ofSeconds(5), 100, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unknown app.assessor.provider 'gpt-9'");
    }

    @Test
    void successfulLlmAssessmentIsUsedAndItsRepliesAndToolCallsAreAudited() {
        model.toolCalls(call("1", "getServiceTier", "{\"service\": \"svc\"}"))
                .reply(validJson(0.3, "LOW", 0.8));

        RiskAssessment a = fake().assess(AssessmentFixtures.safeRequest());

        assertThat(a.riskScore()).isEqualTo(0.3);
        assertThat(a.metadata().assessor()).isEqualTo(FakeLlmAssessor.NAME);
        assertThat(a.metadata().fallbackUsed()).isFalse();
        assertThat(registry.get("deployagent.llm.latency").tags("provider", "fake", "outcome", "success").timer()
                .count()).isEqualTo(1);
        assertThat(registry.get("deployagent.llm.calls").counter().count()).isEqualTo(2);
        assertThat(registry.get("deployagent.llm.tokens").tag("type", "input").counter().count()).isEqualTo(200);
        assertThat(registry.get("deployagent.llm.tokens").tag("type", "output").counter().count()).isEqualTo(40);
        verify(audit).record(any(), eq(AuditEventType.TOOL_CALLED), eq("agent:fake"), any());
        verify(audit).record(any(), eq(AuditEventType.MODEL_OUTPUT), eq("agent:fake"), any());
        verify(audit, never()).record(any(), eq(AuditEventType.ASSESSOR_FALLBACK), anyString(), any());
    }

    @Test
    void theModelCannotBeLessStrictThanTheRuleBasedBaseline() {
        model.reply(validJson(0.1, "LOW", 0.99));

        RiskAssessment a = fake().assess(AssessmentFixtures.riskyPaymentsRequest());

        assertThat(a.riskScore()).isEqualTo(0.85);
        assertThat(a.level()).isEqualTo(RiskLevel.HIGH);
        assertThat(a.confidence()).isEqualTo(0.9);
        assertThat(a.reasons()).contains("Scripted reason")
                .anyMatch(r -> r.startsWith("Rule-based baseline applied: the model's score 0.10"));
        assertThat(a.metadata().assessor()).isEqualTo(FakeLlmAssessor.NAME);
    }

    @Test
    void aStricterModelAssessmentIsKeptAsIs() {
        RiskAssessment strict = new RiskAssessment(0.9, RiskLevel.HIGH, List.of("model"), 0.5, null,
                AssessmentMetadata.deterministic("fake", 1));

        assertThat(GuardedRiskAssessor.applyBaseline(strict, ruleBased.assess(AssessmentFixtures.safeRequest())))
                .isSameAs(strict);
    }

    @Test
    void notConfiguredFallsBackWithoutCallingTheModel() {
        RiskAssessment a = guarded(FakeLlmAssessor.NAME, Duration.ofSeconds(5), 100, false)
                .assess(AssessmentFixtures.safeRequest());

        assertFellBack(a, FallbackReason.NOT_CONFIGURED);
        assertThat(model.requests).isEmpty();
        assertThat(registry.get("deployagent.assessor.fallbacks").tag("reason", "NOT_CONFIGURED").counter().count())
                .isEqualTo(1);
        assertThat(registry.find("deployagent.llm.latency").timer()).as("no LLM attempt was made").isNull();
        assertThat(fallbackPayload()).containsEntry("requestedAssessor", "fake").containsEntry("reason",
                FallbackReason.NOT_CONFIGURED);
    }

    @Test
    void dailyCapFallsBackWithoutCallingTheModel() {
        when(assessments.sumLlmCallsSince(Instant.parse("2026-03-10T00:00:00Z"))).thenReturn(100);

        RiskAssessment a = fake().assess(AssessmentFixtures.safeRequest());

        assertFellBack(a, FallbackReason.DAILY_CAP_REACHED);
        assertThat(a.metadata().llmCalls()).isZero();
        assertThat(model.requests).isEmpty();
        assertThat(fallbackPayload()).containsEntry("detail", "100 of 100 daily LLM calls used");
    }

    @Test
    void slowModelTimesOut() {
        model.then(request -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("should have been abandoned");
        });

        long start = System.nanoTime();
        RiskAssessment a = guarded(FakeLlmAssessor.NAME, Duration.ofMillis(200), 100, true)
                .assess(AssessmentFixtures.safeRequest());

        assertFellBack(a, FallbackReason.TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(a.metadata().llmCalls()).isEqualTo(1);
    }

    @Test
    void rateLimitingFallsBack() {
        model.fail(new RateLimitException("quota exceeded"));

        assertFellBack(fake().assess(AssessmentFixtures.safeRequest()), FallbackReason.RATE_LIMITED);
    }

    @Test
    void http429FallsBackAsRateLimited() {
        model.fail(new HttpException(429, "Resource has been exhausted"));

        assertFellBack(fake().assess(AssessmentFixtures.safeRequest()), FallbackReason.RATE_LIMITED);
    }

    @Test
    void otherProviderErrorsFallBack() {
        model.fail(new HttpException(503, "unavailable"));
        assertFellBack(fake().assess(AssessmentFixtures.safeRequest()), FallbackReason.PROVIDER_ERROR);
    }

    @Test
    void unparseableOutputFallsBackAndStillCountsTheCallsAndReplies() {
        model.reply("no").reply("still no");

        RiskAssessment a = fake().assess(AssessmentFixtures.safeRequest());

        assertFellBack(a, FallbackReason.UNPARSEABLE_OUTPUT);
        assertThat(a.metadata().llmCalls()).isEqualTo(2);
        assertThat(registry.get("deployagent.llm.latency").tag("outcome", "UNPARSEABLE_OUTPUT").timer().count())
                .isEqualTo(1);
        assertThat(registry.get("deployagent.llm.tokens").tag("type", "input").counter().count()).isEqualTo(200);
        assertThat(registry.get("deployagent.assessor.fallbacks").tag("reason", "UNPARSEABLE_OUTPUT").counter()
                .count()).isEqualTo(1);
        assertThat(a.metadata().inputTokens()).isEqualTo(200);
        assertThat(a.riskScore()).isEqualTo(ruleBased.assess(AssessmentFixtures.safeRequest()).riskScore());
        verify(audit, times(2))
                .record(any(), eq(AuditEventType.MODEL_OUTPUT), eq("agent:fake"), any());
    }

    @Test
    void timeoutsInsideTheProviderAreClassifiedAsTimeouts() {
        assertThat(GuardedRiskAssessor.classify(new RuntimeException(
                new dev.langchain4j.exception.TimeoutException("read timed out"))))
                .isEqualTo(FallbackReason.TIMEOUT);
        assertThat(GuardedRiskAssessor.classify(new IllegalArgumentException("bad")))
                .isEqualTo(FallbackReason.PROVIDER_ERROR);
    }
}
