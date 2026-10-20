package com.deployagent.deployment;

import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.job.JobQueue;
import com.deployagent.observability.TraceContext;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeploymentService {

    public record CreateCommand(String service, Environment environment, String commitRef, String requestedBy,
            Instant scheduledFor, String traceId) {
    }

    private final DeploymentRepository deployments;
    private final AuditLog audit;
    private final JobQueue jobQueue;
    private final Clock clock;

    public DeploymentService(DeploymentRepository deployments, AuditLog audit, JobQueue jobQueue, Clock clock) {
        this.deployments = deployments;
        this.audit = audit;
        this.jobQueue = jobQueue;
        this.clock = clock;
    }

    /** Persists the request and its first job in one transaction, so a crash can't leave one without the other. */
    @Transactional
    public DeploymentRequest create(CreateCommand command) {
        Instant now = clock.instant();
        String traceId = command.traceId() != null ? command.traceId() : UUID.randomUUID().toString();
        DeploymentRequest request = new DeploymentRequest(
                UUID.randomUUID(),
                command.service(),
                command.environment(),
                command.commitRef(),
                command.requestedBy(),
                command.scheduledFor() != null ? command.scheduledFor() : now,
                DeploymentStatus.RECEIVED,
                traceId,
                null,
                0,
                now,
                now);
        deployments.insert(request);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("service", request.service());
        payload.put("environment", request.environment());
        payload.put("commitRef", request.commitRef());
        payload.put("scheduledFor", request.scheduledFor().toString());
        // A seed request creates several deployments; each audit row must carry its own deployment's trace.
        try (var trace = TraceContext.open(traceId)) {
            audit.record(request.id(), AuditEventType.DEPLOYMENT_CREATED,
                    command.requestedBy() != null ? AuditLog.human(command.requestedBy()) : AuditLog.SYSTEM,
                    payload);
        }

        jobQueue.enqueueAdvance(request.id());
        return request;
    }
}
