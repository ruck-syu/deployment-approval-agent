package com.deployagent.deployment;

import com.deployagent.context.ContextSnapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DeploymentRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public DeploymentRepository(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void insert(DeploymentRequest d) {
        jdbc.sql("""
                INSERT INTO deployment_request (id, service, environment, commit_ref, requested_by, scheduled_for,
                    status, trace_id, version, created_at, updated_at)
                VALUES (:id, :service, :environment, :commitRef, :requestedBy, :scheduledFor,
                    :status, :traceId, 0, :createdAt, :createdAt)
                """)
                .param("id", d.id())
                .param("service", d.service())
                .param("environment", d.environment().name())
                .param("commitRef", d.commitRef())
                .param("requestedBy", d.requestedBy())
                .param("scheduledFor", Timestamp.from(d.scheduledFor()))
                .param("status", d.status().name())
                .param("traceId", d.traceId())
                .param("createdAt", Timestamp.from(d.createdAt()))
                .update();
    }

    public Optional<DeploymentRequest> findById(UUID id) {
        return jdbc.sql("SELECT * FROM deployment_request WHERE id = :id")
                .param("id", id)
                .query(this::map)
                .optional();
    }

    public List<DeploymentRequest> list(DeploymentStatus status, int limit) {
        if (status == null) {
            return jdbc.sql("SELECT * FROM deployment_request ORDER BY created_at DESC LIMIT :limit")
                    .param("limit", limit)
                    .query(this::map)
                    .list();
        }
        return jdbc.sql("SELECT * FROM deployment_request WHERE status = :status ORDER BY created_at DESC LIMIT :limit")
                .param("status", status.name())
                .param("limit", limit)
                .query(this::map)
                .list();
    }

    public boolean isEmpty() {
        return !jdbc.sql("SELECT EXISTS (SELECT 1 FROM deployment_request)").query(Boolean.class).single();
    }

    public List<DeploymentRequest> findByStatusIn(Collection<DeploymentStatus> statuses) {
        return jdbc.sql("SELECT * FROM deployment_request WHERE status IN (:statuses) ORDER BY created_at")
                .param("statuses", statuses.stream().map(Enum::name).toList())
                .query(this::map)
                .list();
    }

    /**
     * Compare-and-set status change. Returns false if the row is no longer in {@code from},
     * which is how two concurrent actors (e.g. a human click and a timeout job) are kept from both winning.
     */
    public boolean updateStatus(UUID id, DeploymentStatus from, DeploymentStatus to, Instant now) {
        int rows = jdbc.sql("""
                UPDATE deployment_request SET status = :to, version = version + 1, updated_at = :now
                WHERE id = :id AND status = :from
                """)
                .param("to", to.name())
                .param("from", from.name())
                .param("now", Timestamp.from(now))
                .param("id", id)
                .update();
        return rows == 1;
    }

    public void saveContext(UUID id, ContextSnapshot context, Instant now) {
        jdbc.sql("UPDATE deployment_request SET context = CAST(:context AS jsonb), updated_at = :now WHERE id = :id")
                .param("context", toJson(context))
                .param("now", Timestamp.from(now))
                .param("id", id)
                .update();
    }

    private DeploymentRequest map(ResultSet rs, int rowNum) throws SQLException {
        String contextJson = rs.getString("context");
        return new DeploymentRequest(
                rs.getObject("id", UUID.class),
                rs.getString("service"),
                Environment.valueOf(rs.getString("environment")),
                rs.getString("commit_ref"),
                rs.getString("requested_by"),
                rs.getTimestamp("scheduled_for").toInstant(),
                DeploymentStatus.valueOf(rs.getString("status")),
                rs.getString("trace_id"),
                contextJson == null ? null : fromJson(contextJson),
                rs.getInt("version"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private String toJson(ContextSnapshot context) {
        try {
            return objectMapper.writeValueAsString(context);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise context", e);
        }
    }

    private ContextSnapshot fromJson(String json) {
        try {
            return objectMapper.readValue(json, ContextSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read stored context", e);
        }
    }
}
