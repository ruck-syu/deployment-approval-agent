package com.deployagent.assessment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AssessmentRepository {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public AssessmentRepository(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public long insert(UUID deploymentId, RiskAssessment a, String humanQuestion, Instant now) {
        AssessmentMetadata m = a.metadata();
        return jdbc.sql("""
                INSERT INTO assessment (deployment_id, requested_assessor, assessor, model_name, prompt_version,
                    risk_score, level, confidence, reasons, question_answer, human_question, fallback_used,
                    fallback_reason, input_tokens, output_tokens, llm_calls, latency_ms, created_at)
                VALUES (:deploymentId, :requestedAssessor, :assessor, :modelName, :promptVersion,
                    :riskScore, :level, :confidence, CAST(:reasons AS jsonb), :questionAnswer, :humanQuestion,
                    :fallbackUsed, :fallbackReason, :inputTokens, :outputTokens, :llmCalls, :latencyMs, :now)
                RETURNING id
                """)
                .param("deploymentId", deploymentId)
                .param("requestedAssessor", m.requestedAssessor())
                .param("assessor", m.assessor())
                .param("modelName", m.modelName())
                .param("promptVersion", m.promptVersion())
                .param("riskScore", scale(a.riskScore()))
                .param("level", a.level().name())
                .param("confidence", scale(a.confidence()))
                .param("reasons", toJson(a.reasons()))
                .param("questionAnswer", a.questionAnswer())
                .param("humanQuestion", humanQuestion)
                .param("fallbackUsed", m.fallbackUsed())
                .param("fallbackReason", m.fallbackReason() == null ? null : m.fallbackReason().name())
                .param("inputTokens", m.inputTokens())
                .param("outputTokens", m.outputTokens())
                .param("llmCalls", m.llmCalls())
                .param("latencyMs", m.latencyMs())
                .param("now", Timestamp.from(now))
                .query(Long.class)
                .single();
    }

    public List<StoredAssessment> findByDeployment(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM assessment WHERE deployment_id = :id ORDER BY id")
                .param("id", deploymentId)
                .query(this::map)
                .list();
    }

    public Optional<StoredAssessment> findLatest(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM assessment WHERE deployment_id = :id ORDER BY id DESC LIMIT 1")
                .param("id", deploymentId)
                .query(this::map)
                .optional();
    }

    /** LLM calls made since {@code since}; the daily budget is restart-safe because it is derived from stored rows. */
    public int sumLlmCallsSince(Instant since) {
        return jdbc.sql("SELECT COALESCE(SUM(llm_calls), 0) FROM assessment WHERE created_at >= :since")
                .param("since", Timestamp.from(since))
                .query(Integer.class)
                .single();
    }

    private StoredAssessment map(ResultSet rs, int rowNum) throws SQLException {
        String fallbackReason = rs.getString("fallback_reason");
        AssessmentMetadata metadata = new AssessmentMetadata(
                rs.getString("requested_assessor"),
                rs.getString("assessor"),
                rs.getString("model_name"),
                rs.getString("prompt_version"),
                rs.getInt("input_tokens"),
                rs.getInt("output_tokens"),
                rs.getInt("llm_calls"),
                rs.getBoolean("fallback_used"),
                fallbackReason == null ? null : FallbackReason.valueOf(fallbackReason),
                rs.getLong("latency_ms"));
        RiskAssessment assessment = new RiskAssessment(
                rs.getBigDecimal("risk_score").doubleValue(),
                RiskLevel.valueOf(rs.getString("level")),
                fromJson(rs.getString("reasons")),
                rs.getBigDecimal("confidence").doubleValue(),
                rs.getString("question_answer"),
                metadata);
        return new StoredAssessment(rs.getLong("id"), rs.getObject("deployment_id", UUID.class), assessment,
                rs.getString("human_question"), rs.getTimestamp("created_at").toInstant());
    }

    private static BigDecimal scale(double value) {
        return BigDecimal.valueOf(value).setScale(3, RoundingMode.HALF_UP);
    }

    private String toJson(List<String> reasons) {
        try {
            return objectMapper.writeValueAsString(reasons);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> fromJson(String json) {
        try {
            return objectMapper.readValue(json, STRING_LIST);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
