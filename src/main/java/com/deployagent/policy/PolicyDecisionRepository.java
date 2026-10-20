package com.deployagent.policy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PolicyDecisionRepository {

    private static final TypeReference<List<FiredRule>> FIRED_RULES = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public PolicyDecisionRepository(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public long insert(UUID deploymentId, long assessmentId, PolicyDecision decision, Map<String, Object> config,
            Instant now) {
        return jdbc.sql("""
                INSERT INTO policy_decision (deployment_id, assessment_id, outcome, fired_rules, policy_config, created_at)
                VALUES (:deploymentId, :assessmentId, :outcome, CAST(:firedRules AS jsonb), CAST(:config AS jsonb), :now)
                RETURNING id
                """)
                .param("deploymentId", deploymentId)
                .param("assessmentId", assessmentId)
                .param("outcome", decision.outcome().name())
                .param("firedRules", toJson(decision.firedRules()))
                .param("config", toJson(config))
                .param("now", Timestamp.from(now))
                .query(Long.class)
                .single();
    }

    public List<StoredPolicyDecision> findByDeployment(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM policy_decision WHERE deployment_id = :id ORDER BY id")
                .param("id", deploymentId)
                .query(this::map)
                .list();
    }

    private StoredPolicyDecision map(ResultSet rs, int rowNum) throws SQLException {
        try {
            return new StoredPolicyDecision(
                    rs.getLong("id"),
                    rs.getObject("deployment_id", UUID.class),
                    rs.getLong("assessment_id"),
                    PolicyOutcome.valueOf(rs.getString("outcome")),
                    objectMapper.readValue(rs.getString("fired_rules"), FIRED_RULES),
                    objectMapper.readTree(rs.getString("policy_config")),
                    rs.getTimestamp("created_at").toInstant());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt policy decision " + rs.getLong("id"), e);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
