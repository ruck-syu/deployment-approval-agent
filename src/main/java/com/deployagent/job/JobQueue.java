package com.deployagent.job;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Producer side of the job table. Wakes the in-process worker so new work starts without waiting for a poll. */
@Component
public class JobQueue {

    /** Published after the job row is committed; the worker listens and cuts its idle sleep short. */
    public record JobEnqueued(JobType type) {
    }

    private final JobRepository jobs;
    private final JobProperties properties;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public JobQueue(JobRepository jobs, JobProperties properties, ApplicationEventPublisher events, Clock clock) {
        this.jobs = jobs;
        this.properties = properties;
        this.events = events;
        this.clock = clock;
    }

    public boolean enqueueAdvance(UUID deploymentId) {
        return enqueue(JobType.ADVANCE, deploymentId, Map.of(), clock.instant());
    }

    public boolean enqueue(JobType type, UUID deploymentId, Map<String, Object> payload, Instant runAt) {
        boolean inserted = jobs.insert(type, deploymentId, payload, runAt, properties.maxAttempts(), clock.instant());
        if (inserted) {
            wakeWorkerAfterCommit(type);
        }
        return inserted;
    }

    // Waking the worker before commit would let it poll, see nothing, and go back to sleep.
    private void wakeWorkerAfterCommit(JobType type) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    events.publishEvent(new JobEnqueued(type));
                }
            });
        } else {
            events.publishEvent(new JobEnqueued(type));
        }
    }
}
