package com.deployagent.assessment;

import com.deployagent.assessment.llm.LlmRiskAssessor;
import com.deployagent.assessment.llm.LlmRun;
import com.deployagent.assessment.llm.UnparseableOutputException;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.observability.DeploymentMetrics;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.RateLimitException;
import jakarta.annotation.PreDestroy;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * The assessor the workflow uses. It runs the configured provider and guarantees an assessment comes back:
 * <ol>
 *   <li>{@code rule-based} is used directly.</li>
 *   <li>An LLM provider is skipped for the rule-based assessor when it is not configured or the daily call cap is
 *       reached, and replaced by it on timeout, rate limiting, invalid output or any other provider error.</li>
 *   <li>A successful LLM assessment is never less strict than the rule-based baseline (see {@link #applyBaseline}).
 *   </li>
 * </ol>
 * Every model reply, tool call and fallback is written to the audit log.
 */
@Primary
@Component
public class GuardedRiskAssessor implements RiskAssessor {

    private static final Logger log = LoggerFactory.getLogger(GuardedRiskAssessor.class);
    private static final int MAX_AUDITED_REPLY_LENGTH = 4000;

    private final AssessorProperties properties;
    private final RuleBasedRiskAssessor ruleBased;
    private final LlmRiskAssessor llm;
    private final AssessmentRepository assessments;
    private final AuditLog audit;
    private final DeploymentMetrics metrics;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    // Virtual threads: the LLM call only waits on I/O, and the caller needs a thread it can abandon on timeout.
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public GuardedRiskAssessor(AssessorProperties properties, RuleBasedRiskAssessor ruleBased,
            List<LlmRiskAssessor> llmAssessors, AssessmentRepository assessments, AuditLog audit,
            DeploymentMetrics metrics, ObjectMapper objectMapper, Clock clock) {
        this.properties = properties;
        this.ruleBased = ruleBased;
        this.assessments = assessments;
        this.audit = audit;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
        this.clock = clock;
        Map<String, LlmRiskAssessor> byName = llmAssessors.stream()
                .collect(Collectors.toMap(LlmRiskAssessor::name, Function.identity()));
        if (RuleBasedRiskAssessor.NAME.equals(properties.provider())) {
            this.llm = null;
        } else if (byName.containsKey(properties.provider())) {
            this.llm = byName.get(properties.provider());
        } else {
            throw new IllegalStateException("Unknown app.assessor.provider '%s'; expected %s or one of %s"
                    .formatted(properties.provider(), RuleBasedRiskAssessor.NAME, byName.keySet()));
        }
    }

    @Override
    public String name() {
        return properties.provider();
    }

    @Override
    public RiskAssessment assess(AssessmentRequest request) {
        if (llm == null) {
            return ruleBased.assess(request);
        }
        long start = System.nanoTime();
        LlmRun run = new LlmRun();
        if (!llm.isConfigured()) {
            return fallback(request, run, FallbackReason.NOT_CONFIGURED, llm.name() + " is not configured", start);
        }
        int callsToday = assessments.sumLlmCallsSince(clock.instant().truncatedTo(ChronoUnit.DAYS));
        if (callsToday >= properties.dailyLlmCallCap()) {
            return fallback(request, run, FallbackReason.DAILY_CAP_REACHED,
                    "%d of %d daily LLM calls used".formatted(callsToday, properties.dailyLlmCallCap()), start);
        }

        AssessmentRequest audited = withAuditedToolCalls(request);
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        Future<RiskAssessment> future = executor.submit(() -> {
            // Carry the trace id over so audit rows and logs from tool calls stay correlated.
            if (mdc != null) {
                MDC.setContextMap(mdc);
            }
            try {
                return llm.assess(audited, run);
            } finally {
                MDC.clear();
            }
        });
        try {
            RiskAssessment assessment = future.get(properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
            auditReplies(request.deployment().id(), run);
            recordAttempt(run, "success", start);
            return applyBaseline(assessment, ruleBased.assess(request));
        } catch (TimeoutException e) {
            future.cancel(true);
            auditReplies(request.deployment().id(), run);
            return failedAttempt(request, run, FallbackReason.TIMEOUT,
                    "no assessment within " + properties.timeout(), start);
        } catch (ExecutionException e) {
            auditReplies(request.deployment().id(), run);
            Throwable cause = e.getCause();
            log.warn("{} assessment failed: {}", llm.name(), cause.toString());
            return failedAttempt(request, run, classify(cause), cause.getMessage(), start);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return failedAttempt(request, run, FallbackReason.PROVIDER_ERROR, "interrupted", start);
        }
    }

    private RiskAssessment failedAttempt(AssessmentRequest request, LlmRun run, FallbackReason reason,
            String detail, long start) {
        recordAttempt(run, reason.name(), start);
        return fallback(request, run, reason, detail, start);
    }

    private void recordAttempt(LlmRun run, String outcome, long start) {
        metrics.llmAttempt(llm.name(), outcome, Duration.ofNanos(System.nanoTime() - start), run.calls(),
                run.inputTokens(), run.outputTokens());
    }

    static FallbackReason classify(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof UnparseableOutputException) {
                return FallbackReason.UNPARSEABLE_OUTPUT;
            }
            if (t instanceof RateLimitException || t instanceof HttpException http && http.statusCode() == 429) {
                return FallbackReason.RATE_LIMITED;
            }
            // Fully qualified: java.util.concurrent.TimeoutException is imported for Future#get.
            if (t instanceof dev.langchain4j.exception.TimeoutException || t instanceof HttpTimeoutException
                    || t instanceof SocketTimeoutException) {
                return FallbackReason.TIMEOUT;
            }
        }
        return FallbackReason.PROVIDER_ERROR;
    }

    /**
     * The LLM advises: it can raise the risk score or lower the confidence, but never below the rule-based
     * baseline. Without this, a model that misreads a payments migration as harmless could auto-approve it.
     */
    static RiskAssessment applyBaseline(RiskAssessment llmAssessment, RiskAssessment baseline) {
        if (llmAssessment.riskScore() >= baseline.riskScore() && llmAssessment.confidence() <= baseline.confidence()) {
            return llmAssessment;
        }
        double score = Math.max(llmAssessment.riskScore(), baseline.riskScore());
        double confidence = Math.min(llmAssessment.confidence(), baseline.confidence());
        RiskLevel level = RiskLevel.fromScore(score).compareTo(llmAssessment.level()) > 0
                ? RiskLevel.fromScore(score) : llmAssessment.level();
        List<String> reasons = new ArrayList<>(llmAssessment.reasons());
        reasons.add(("Rule-based baseline applied: the model's score %.2f / confidence %.2f was less strict than "
                + "the baseline's %.2f / %.2f").formatted(llmAssessment.riskScore(), llmAssessment.confidence(),
                baseline.riskScore(), baseline.confidence()));
        return new RiskAssessment(score, level, reasons, confidence, llmAssessment.questionAnswer(),
                llmAssessment.metadata());
    }

    private RiskAssessment fallback(AssessmentRequest request, LlmRun run, FallbackReason reason, String detail,
            long start) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestedAssessor", llm.name());
        payload.put("fallbackAssessor", ruleBased.name());
        payload.put("reason", reason);
        payload.put("detail", detail == null ? "" : detail);
        payload.put("llmCalls", run.calls());
        audit.record(request.deployment().id(), AuditEventType.ASSESSOR_FALLBACK, AuditLog.SYSTEM, payload);
        metrics.fallback(llm.name(), reason);

        RiskAssessment assessment = ruleBased.assess(request);
        return assessment.withMetadata(new AssessmentMetadata(llm.name(), ruleBased.name(), null, null,
                run.inputTokens(), run.outputTokens(), run.calls(), true, reason,
                (System.nanoTime() - start) / 1_000_000));
    }

    private AssessmentRequest withAuditedToolCalls(AssessmentRequest request) {
        UUID deploymentId = request.deployment().id();
        String actor = AuditLog.agent(llm.name());
        return new AssessmentRequest(request.deployment(), request.context(), request.humanQuestions(),
                (tool, arguments, result) -> {
                    request.toolCalls().onToolCall(tool, arguments, result);
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("tool", tool);
                    payload.put("arguments", parse(arguments));
                    payload.put("result", parse(result));
                    audit.record(deploymentId, AuditEventType.TOOL_CALLED, actor, payload);
                });
    }

    private void auditReplies(UUID deploymentId, LlmRun run) {
        for (LlmRun.Reply reply : run.replies()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", run.modelName() != null ? run.modelName() : llm.configuredModel());
            payload.put("promptVersion", llm.promptVersion());
            payload.put("attempt", reply.attempt());
            payload.put("accepted", reply.rejection() == null);
            if (reply.rejection() != null) {
                payload.put("rejection", reply.rejection());
            }
            String text = reply.text() == null ? "" : reply.text();
            payload.put("text", text.length() > MAX_AUDITED_REPLY_LENGTH
                    ? text.substring(0, MAX_AUDITED_REPLY_LENGTH) + "…" : text);
            audit.record(deploymentId, AuditEventType.MODEL_OUTPUT, AuditLog.agent(llm.name()), payload);
        }
    }

    private JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return TextNode.valueOf("");
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            return TextNode.valueOf(json);
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
