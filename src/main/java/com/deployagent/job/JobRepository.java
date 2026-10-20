package com.deployagent.job;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JobRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public JobRepository(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** Returns false when an equivalent pending job already exists (see uq_job_one_pending_advance). */
    public boolean insert(JobType type, UUID deploymentId, Map<String, Object> payload, Instant runAt,
            int maxAttempts, Instant now) {
        int rows = jdbc.sql("""
                INSERT INTO job (type, deployment_id, payload, status, attempts, max_attempts, run_at, created_at, updated_at)
                VALUES (:type, :deploymentId, CAST(:payload AS jsonb), 'PENDING', 0, :maxAttempts, :runAt, :now, :now)
                ON CONFLICT DO NOTHING
                """)
                .param("type", type.name())
                .param("deploymentId", deploymentId)
                .param("payload", toJson(payload))
                .param("maxAttempts", maxAttempts)
                .param("runAt", Timestamp.from(runAt))
                .param("now", Timestamp.from(now))
                .update();
        return rows == 1;
    }

    /**
     * Atomically claims the oldest due job. FOR UPDATE SKIP LOCKED lets several workers poll the same
     * table without blocking each other or claiming the same row. A RUNNING job whose lease expired
     * (its worker died mid-job) is claimable again, so a crash never strands work.
     */
    public Optional<Job> claimNext(String workerId, Instant now, Instant leaseExpiredBefore) {
        return jdbc.sql("""
                UPDATE job SET status = 'RUNNING', attempts = attempts + 1, locked_at = :now,
                    locked_by = :workerId, updated_at = :now
                WHERE id = (
                    SELECT id FROM job
                    WHERE (status = 'PENDING' AND run_at <= :now)
                       OR (status = 'RUNNING' AND locked_at < :leaseExpiredBefore)
                    ORDER BY run_at, id
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1)
                RETURNING *
                """)
                .param("now", Timestamp.from(now))
                .param("workerId", workerId)
                .param("leaseExpiredBefore", Timestamp.from(leaseExpiredBefore))
                .query(this::map)
                .optional();
    }

    public void markDone(long id, Instant now) {
        jdbc.sql("UPDATE job SET status = 'DONE', locked_at = NULL, locked_by = NULL, updated_at = :now WHERE id = :id")
                .param("now", Timestamp.from(now))
                .param("id", id)
                .update();
    }

    public void scheduleRetry(long id, String error, Instant retryAt, Instant now) {
        jdbc.sql("""
                UPDATE job SET status = 'PENDING', last_error = :error, run_at = :retryAt,
                    locked_at = NULL, locked_by = NULL, updated_at = :now
                WHERE id = :id
                """)
                .param("error", truncate(error))
                .param("retryAt", Timestamp.from(retryAt))
                .param("now", Timestamp.from(now))
                .param("id", id)
                .update();
    }

    public void markFailed(long id, String error, Instant now) {
        jdbc.sql("""
                UPDATE job SET status = 'FAILED', last_error = :error, locked_at = NULL, locked_by = NULL, updated_at = :now
                WHERE id = :id
                """)
                .param("error", truncate(error))
                .param("now", Timestamp.from(now))
                .param("id", id)
                .update();
    }

    /** Earliest run_at among pending jobs; the worker sleeps until then instead of polling blindly. */
    public Optional<Instant> nextRunAt() {
        return jdbc.sql("SELECT MIN(run_at) FROM job WHERE status = 'PENDING'")
                .query((rs, n) -> rs.getTimestamp(1))
                .optional()
                .map(Timestamp::toInstant);
    }

    public int reclaimAllRunning(Instant now) {
        return jdbc.sql("""
                UPDATE job SET status = 'PENDING', locked_at = NULL, locked_by = NULL, run_at = :now, updated_at = :now
                WHERE status = 'RUNNING'
                """)
                .param("now", Timestamp.from(now))
                .update();
    }

    public boolean hasActiveJob(UUID deploymentId, JobType type) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM job WHERE deployment_id = :id AND type = :type
                    AND status IN ('PENDING', 'RUNNING'))
                """)
                .param("id", deploymentId)
                .param("type", type.name())
                .query(Boolean.class)
                .single();
    }

    /** True if an approval task already has a timeout job that is queued, running or has run. */
    public boolean hasTimeoutJob(long approvalTaskId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM job WHERE type = 'APPROVAL_TIMEOUT'
                    AND (payload->>'taskId')::bigint = :taskId AND status IN ('PENDING', 'RUNNING', 'DONE'))
                """)
                .param("taskId", approvalTaskId)
                .query(Boolean.class)
                .single();
    }

    public List<Job> findByDeployment(UUID deploymentId) {
        return jdbc.sql("SELECT * FROM job WHERE deployment_id = :id ORDER BY id")
                .param("id", deploymentId)
                .query(this::map)
                .list();
    }

    private Job map(ResultSet rs, int rowNum) throws SQLException {
        try {
            return new Job(
                    rs.getLong("id"),
                    JobType.valueOf(rs.getString("type")),
                    rs.getObject("deployment_id", UUID.class),
                    objectMapper.readTree(rs.getString("payload")),
                    JobStatus.valueOf(rs.getString("status")),
                    rs.getInt("attempts"),
                    rs.getInt("max_attempts"),
                    rs.getTimestamp("run_at").toInstant());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt job payload", e);
        }
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Could not serialise job payload", e);
        }
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 2000 ? error.substring(0, 2000) : error;
    }
}
