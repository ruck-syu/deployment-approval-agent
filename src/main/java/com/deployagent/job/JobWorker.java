package com.deployagent.job;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Single background thread that drains the job table.
 *
 * <p>One thread is enough for a 0.1 CPU free-tier box, and SKIP LOCKED makes it safe to run more
 * instances later. Instead of polling every second, it sleeps until the next job is due (capped at
 * {@code maxIdle}) and is woken early by {@link JobQueue.JobEnqueued} events, so an idle service lets
 * the serverless database suspend.
 */
@Component
public class JobWorker implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(JobWorker.class);

    private final JobRepository jobs;
    private final JobProperties properties;
    private final Clock clock;
    private final Map<JobType, JobHandler> handlers = new EnumMap<>(JobType.class);
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final Semaphore wakeUp = new Semaphore(0);

    private volatile boolean running;
    private Thread thread;

    public JobWorker(JobRepository jobs, JobProperties properties, Clock clock, List<JobHandler> handlerList) {
        this.jobs = jobs;
        this.properties = properties;
        this.clock = clock;
        handlerList.forEach(h -> handlers.put(h.type(), h));
    }

    /**
     * Claims and runs at most one due job. Returns true if a job was processed.
     * Public so tests can drive the queue deterministically with the background thread disabled.
     */
    public boolean processNextJob() {
        Instant now = clock.instant();
        Optional<Job> claimed = jobs.claimNext(workerId, now, now.minus(properties.lease()));
        if (claimed.isEmpty()) {
            return false;
        }
        Job job = claimed.get();
        JobHandler handler = handlers.get(job.type());
        try (var jobMdc = MDC.putCloseable("jobId", String.valueOf(job.id()))) {
            try {
                if (handler == null) {
                    throw new IllegalStateException("No handler for job type " + job.type());
                }
                handler.handle(job);
                jobs.markDone(job.id(), clock.instant());
            } catch (Exception e) {
                handleFailure(job, handler, e);
            }
        }
        return true;
    }

    /** Runs jobs until none are due. Used by tests and the eval to run the pipeline synchronously. */
    public int drain() {
        int processed = 0;
        while (processNextJob()) {
            processed++;
        }
        return processed;
    }

    @EventListener
    public void onJobEnqueued(JobQueue.JobEnqueued event) {
        wakeUp.release();
    }

    private void handleFailure(Job job, JobHandler handler, Exception e) {
        if (job.attempts() >= job.maxAttempts()) {
            log.error("Job {} ({}) failed permanently after {} attempts", job.id(), job.type(), job.attempts(), e);
            jobs.markFailed(job.id(), e.toString(), clock.instant());
            if (handler != null) {
                try {
                    handler.onPermanentFailure(job, e);
                } catch (Exception inner) {
                    log.error("Permanent-failure hook for job {} failed", job.id(), inner);
                }
            }
        } else {
            Duration delay = properties.retryBackoff().multipliedBy(1L << (job.attempts() - 1));
            log.warn("Job {} ({}) attempt {} failed, retrying in {}: {}", job.id(), job.type(), job.attempts(), delay,
                    e.toString());
            jobs.scheduleRetry(job.id(), e.toString(), clock.instant().plus(delay), clock.instant());
        }
    }

    private void loop() {
        log.info("Job worker {} started", workerId);
        while (running) {
            try {
                if (processNextJob()) {
                    continue;
                }
                if (wakeUp.tryAcquire(idleSleep().toMillis(), TimeUnit.MILLISECONDS)) {
                    wakeUp.drainPermits();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                // Most likely the database is waking up or unreachable; back off and try again.
                log.warn("Job worker poll failed: {}", e.toString());
                sleepQuietly(properties.retryBackoff());
            }
        }
    }

    private Duration idleSleep() {
        Duration untilNext = jobs.nextRunAt()
                .map(next -> Duration.between(clock.instant(), next))
                .orElse(properties.maxIdle());
        if (untilNext.compareTo(properties.minPoll()) < 0) {
            return properties.minPoll();
        }
        return untilNext.compareTo(properties.maxIdle()) > 0 ? properties.maxIdle() : untilNext;
    }

    private void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void start() {
        if (!properties.workerEnabled() || running) {
            return;
        }
        running = true;
        thread = Thread.ofPlatform().name("job-worker").daemon(true).start(this::loop);
    }

    @Override
    public void stop() {
        running = false;
        wakeUp.release();
        if (thread != null) {
            try {
                thread.join(Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
