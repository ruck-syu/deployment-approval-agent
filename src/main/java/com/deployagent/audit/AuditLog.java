package com.deployagent.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Append-only audit trail. There are deliberately no update or delete methods,
 * and a database trigger rejects UPDATE/DELETE on the table as a second line of defence.
 */
@Component
public class AuditLog {

    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);

    public static final String SYSTEM = "system";
    public static final String POLICY_ENGINE = "policy-engine";
    public static final String CONTEXT_GATHERER = "context-gatherer";

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AuditLog(JdbcClient jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public static String human(String name) {
        return "human:" + name;
    }

    public static String agent(String assessor) {
        return "agent:" + assessor;
    }

    public void record(UUID deploymentId, AuditEventType type, String actor, Object payload) {
        String json = toJson(payload == null ? Map.of() : payload);
        jdbc.sql("""
                INSERT INTO audit_event (deployment_id, event_type, actor, trace_id, payload, created_at)
                VALUES (:deploymentId, :type, :actor, :traceId, CAST(:payload AS jsonb), :createdAt)
                """)
                .param("deploymentId", deploymentId)
                .param("type", type.name())
                .param("actor", actor)
                .param("traceId", MDC.get("traceId"))
                .param("payload", json)
                .param("createdAt", Timestamp.from(clock.instant()))
                .update();
        log.info("audit {} actor={} payload={}", type, actor, json);
    }

    public List<AuditEvent> forDeployment(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM audit_event WHERE deployment_id = :id ORDER BY id")
                .param("id", deploymentId)
                .query((rs, n) -> new AuditEvent(
                        rs.getLong("id"),
                        rs.getObject("deployment_id", UUID.class),
                        AuditEventType.valueOf(rs.getString("event_type")),
                        rs.getString("actor"),
                        rs.getString("trace_id"),
                        readTree(rs.getString("payload")),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    private String toJson(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise audit payload", e);
        }
    }

    private JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt audit payload", e);
        }
    }
}
