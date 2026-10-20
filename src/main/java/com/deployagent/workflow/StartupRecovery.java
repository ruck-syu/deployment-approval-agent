package com.deployagent.workflow;

import static com.deployagent.deployment.DeploymentStatus.*;

import com.deployagent.approval.ApprovalTaskRepository;
import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.job.JobProperties;
import com.deployagent.job.JobQueue;
import com.deployagent.job.JobRepository;
import com.deployagent.job.JobType;
import com.deployagent.observability.TraceContext;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Render's free tier stops the container when idle, possibly mid-job. On boot, put every
 * non-terminal deployment back on the queue so nothing is silently stranded.
 */
@Component
public class StartupRecovery {

    private static final Logger log = LoggerFactory.getLogger(StartupRecovery.class);

    private static final EnumSet<DeploymentStatus> AUTOMATED_STATES =
            EnumSet.of(RECEIVED, GATHERING_CONTEXT, ASSESSING, APPROVED, DEPLOYING);

    private final DeploymentRepository deployments;
    private final JobRepository jobs;
    private final JobQueue jobQueue;
    private final ApprovalTaskRepository approvalTasks;
    private final JobProperties properties;
    private final AuditLog audit;
    private final Clock clock;

    public StartupRecovery(DeploymentRepository deployments, JobRepository jobs, JobQueue jobQueue,
            ApprovalTaskRepository approvalTasks, JobProperties properties, AuditLog audit, Clock clock) {
        this.deployments = deployments;
        this.jobs = jobs;
        this.approvalTasks = approvalTasks;
        this.jobQueue = jobQueue;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        try {
            recover();
        } catch (Exception e) {
            // The worker's lease-based reclaim still picks up orphaned jobs later.
            log.error("Startup recovery failed", e);
        }
    }

    public int recover() {
        if (properties.reclaimRunningOnStartup()) {
            int reclaimed = jobs.reclaimAllRunning(clock.instant());
            if (reclaimed > 0) {
                log.info("Reclaimed {} job(s) left RUNNING by a previous process", reclaimed);
            }
        }
        int resumed = 0;
        for (DeploymentRequest d : deployments.findByStatusIn(AUTOMATED_STATES)) {
            if (!jobs.hasActiveJob(d.id(), JobType.ADVANCE) && jobQueue.enqueueAdvance(d.id())) {
                try (var trace = TraceContext.open(d.traceId())) {
                    audit.record(d.id(), AuditEventType.RECOVERED_ON_STARTUP, AuditLog.SYSTEM,
                            Map.of("status", d.status()));
                }
                resumed++;
            }
        }
        resumed += restoreApprovalTimeouts();
        if (resumed > 0) {
            log.info("Resumed {} deployment(s) after restart", resumed);
        }
        return resumed;
    }

    /**
     * A pending approval needs a live timeout job, or escalation would silently never happen.
     * Normally the task and its job commit together; this covers a timeout job that failed permanently.
     */
    private int restoreApprovalTimeouts() {
        int restored = 0;
        Instant now = clock.instant();
        for (DeploymentRequest d : deployments.findByStatusIn(List.of(AWAITING_APPROVAL))) {
            var task = approvalTasks.findPending(d.id());
            if (task.isEmpty() || jobs.hasTimeoutJob(task.get().id())) {
                continue;
            }
            Instant runAt = task.get().dueAt().isAfter(now) ? task.get().dueAt() : now;
            if (jobQueue.enqueue(JobType.APPROVAL_TIMEOUT, d.id(), Map.of("taskId", task.get().id()), runAt)) {
                try (var trace = TraceContext.open(d.traceId())) {
                    audit.record(d.id(), AuditEventType.RECOVERED_ON_STARTUP, AuditLog.SYSTEM,
                            Map.of("status", d.status(), "approvalTaskId", task.get().id()));
                }
                restored++;
            }
        }
        return restored;
    }
}
