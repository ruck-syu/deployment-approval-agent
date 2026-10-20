package com.deployagent.approval;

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
public class ApprovalTaskRepository {

    private final JdbcClient jdbc;

    public ApprovalTaskRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public ApprovalTask insert(UUID deploymentId, long policyDecisionId, String assignee, int escalationLevel,
            Instant dueAt, Instant now) {
        return jdbc.sql("""
                INSERT INTO approval_task (deployment_id, policy_decision_id, assignee, escalation_level, status,
                    due_at, created_at)
                VALUES (:deploymentId, :policyDecisionId, :assignee, :level, 'PENDING', :dueAt, :now)
                RETURNING *
                """)
                .param("deploymentId", deploymentId)
                .param("policyDecisionId", policyDecisionId)
                .param("assignee", assignee)
                .param("level", escalationLevel)
                .param("dueAt", Timestamp.from(dueAt))
                .param("now", Timestamp.from(now))
                .query(this::map)
                .single();
    }

    public Optional<ApprovalTask> findById(long id) {
        return jdbc.sql("SELECT * FROM approval_task WHERE id = :id")
                .param("id", id)
                .query(this::map)
                .optional();
    }

    public Optional<ApprovalTask> findPending(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM approval_task WHERE deployment_id = :id AND status = 'PENDING'")
                .param("id", deploymentId)
                .query(this::map)
                .optional();
    }

    public List<ApprovalTask> findByDeployment(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM approval_task WHERE deployment_id = :id ORDER BY id")
                .param("id", deploymentId)
                .query(this::map)
                .list();
    }

    /** Tasks closed with a question, oldest first; their comments are the questions to put to the agent. */
    public List<ApprovalTask> findInfoRequests(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM approval_task WHERE deployment_id = :id AND status = 'INFO_REQUESTED' ORDER BY id")
                .param("id", deploymentId)
                .query(this::map)
                .list();
    }

    /** Closes a PENDING task. Returns false if it was already closed, e.g. a timeout raced a human click. */
    public boolean close(long id, ApprovalTaskStatus status, String decidedBy, String comment, Instant now) {
        return jdbc.sql("""
                UPDATE approval_task SET status = :status, decided_by = :decidedBy, decision_comment = :comment,
                    decided_at = :now
                WHERE id = :id AND status = 'PENDING'
                """)
                .param("status", status.name())
                .param("decidedBy", decidedBy)
                .param("comment", comment)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .update() == 1;
    }

    private ApprovalTask map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp decidedAt = rs.getTimestamp("decided_at");
        return new ApprovalTask(
                rs.getLong("id"),
                rs.getObject("deployment_id", UUID.class),
                rs.getLong("policy_decision_id"),
                rs.getString("assignee"),
                rs.getInt("escalation_level"),
                ApprovalTaskStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("due_at").toInstant(),
                rs.getString("decided_by"),
                rs.getString("decision_comment"),
                decidedAt == null ? null : decidedAt.toInstant(),
                rs.getTimestamp("created_at").toInstant());
    }
}
