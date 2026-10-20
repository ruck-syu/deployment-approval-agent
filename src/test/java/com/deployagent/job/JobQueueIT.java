package com.deployagent.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.Environment;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class JobQueueIT extends IntegrationTest {

    @Autowired
    JobRepository jobs;
    @Autowired
    DeploymentService deploymentService;
    @Autowired
    Clock clock;

    private UUID newDeployment() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "orders-api", Environment.DEV, "abc123");
        // Creating a deployment enqueues an ADVANCE job; remove it so each test controls the queue itself.
        jdbc.sql("DELETE FROM job").update();
        return d.id();
    }

    @Test
    void concurrentWorkersNeverClaimTheSameJob() throws Exception {
        int jobCount = 40;
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < jobCount; i++) {
            ids.add(newDeployment());
        }
        for (UUID id : ids) {
            jobs.insert(JobType.APPROVAL_TIMEOUT, id, Map.of(), clock.instant(), 3, clock.instant());
        }
        Set<Long> claimed = ConcurrentHashMap.newKeySet();
        AtomicInteger duplicates = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> futures = new ArrayList<>();
        for (int w = 0; w < 4; w++) {
            String workerId = "w" + w;
            futures.add(pool.submit(() -> {
                start.await();
                while (true) {
                    Instant now = Instant.now();
                    var job = jobs.claimNext(workerId, now, now.minus(Duration.ofMinutes(5)));
                    if (job.isEmpty()) {
                        return null;
                    }
                    if (!claimed.add(job.get().id())) {
                        duplicates.incrementAndGet();
                    }
                }
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertThat(duplicates).hasValue(0);
        assertThat(claimed).hasSize(jobCount);
    }

    @Test
    void futureJobsAreNotClaimedUntilDue() {
        Instant now = clock.instant();
        jobs.insert(JobType.APPROVAL_TIMEOUT, newDeployment(), Map.of(), now.plusSeconds(60), 3, now);

        assertThat(jobs.claimNext("w", now, now.minusSeconds(300))).isEmpty();
        assertThat(jobs.claimNext("w", now.plusSeconds(61), now.minusSeconds(300))).isPresent();
    }

    @Test
    void expiredLeaseOnARunningJobIsReclaimed() {
        Instant now = clock.instant();
        jobs.insert(JobType.ADVANCE, newDeployment(), Map.of(), now, 3, now);
        Job first = jobs.claimNext("dead-worker", now, now.minusSeconds(300)).orElseThrow();
        jdbc.sql("UPDATE job SET locked_at = :old WHERE id = :id")
                .param("old", Timestamp.from(now.minus(Duration.ofMinutes(10))))
                .param("id", first.id())
                .update();

        Job reclaimed = jobs.claimNext("new-worker", now, now.minus(Duration.ofMinutes(5))).orElseThrow();

        assertThat(reclaimed.id()).isEqualTo(first.id());
        assertThat(reclaimed.attempts()).isEqualTo(2);
    }

    @Test
    void runningJobWithinItsLeaseIsNotStolen() {
        Instant now = clock.instant();
        jobs.insert(JobType.ADVANCE, newDeployment(), Map.of(), now, 3, now);
        jobs.claimNext("worker-a", now, now.minusSeconds(300)).orElseThrow();

        assertThat(jobs.claimNext("worker-b", now, now.minusSeconds(300))).isEmpty();
    }

    @Test
    void onlyOnePendingAdvanceJobPerDeployment() {
        var id = newDeployment();
        Instant now = clock.instant();

        assertThat(jobs.insert(JobType.ADVANCE, id, Map.of(), now, 3, now)).isTrue();
        assertThat(jobs.insert(JobType.ADVANCE, id, Map.of(), now, 3, now)).isFalse();
        assertThat(jobs.insert(JobType.APPROVAL_TIMEOUT, id, Map.of(), now, 3, now)).isTrue();
    }

    @Test
    void failingJobIsRetriedThenMarkedFailedAndTheHookRuns() {
        var id = newDeployment();
        List<Long> permanentFailures = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger calls = new AtomicInteger();
        JobHandler failing = new JobHandler() {
            @Override
            public JobType type() {
                return JobType.APPROVAL_TIMEOUT;
            }

            @Override
            public void handle(Job job) {
                calls.incrementAndGet();
                throw new IllegalStateException("boom");
            }

            @Override
            public void onPermanentFailure(Job job, Exception cause) {
                permanentFailures.add(job.id());
            }
        };
        JobProperties props = new JobProperties(false, Duration.ofMillis(10), Duration.ofSeconds(1),
                Duration.ofMinutes(5), 3, Duration.ZERO, true);
        JobWorker worker = new JobWorker(jobs, props, clock, List.of(failing));
        jobs.insert(JobType.APPROVAL_TIMEOUT, id, Map.of(), clock.instant(), 3, clock.instant());

        worker.drain();

        assertThat(calls).hasValue(3);
        assertThat(permanentFailures).hasSize(1);
        Job job = jobs.findByDeployment(id).getFirst();
        assertThat(job.status()).isEqualTo(JobStatus.FAILED);
        assertThat(job.attempts()).isEqualTo(3);
    }

    @Test
    void backgroundWorkerPicksUpWorkWhenWoken() throws Exception {
        var id = newDeployment();
        CountDownLatch handled = new CountDownLatch(1);
        JobHandler handler = new JobHandler() {
            @Override
            public JobType type() {
                return JobType.APPROVAL_TIMEOUT;
            }

            @Override
            public void handle(Job job) {
                handled.countDown();
            }
        };
        // maxIdle of one minute: the job is only picked up promptly because of the wake-up signal.
        JobProperties props = new JobProperties(true, Duration.ofMillis(10), Duration.ofMinutes(1),
                Duration.ofMinutes(5), 3, Duration.ofMillis(10), true);
        JobWorker worker = new JobWorker(jobs, props, clock, List.of(handler));
        worker.start();
        try {
            Thread.sleep(200); // let the worker find an empty queue and go to sleep
            jobs.insert(JobType.APPROVAL_TIMEOUT, id, Map.of(), clock.instant(), 3, clock.instant());
            worker.onJobEnqueued(new JobQueue.JobEnqueued(JobType.APPROVAL_TIMEOUT));

            assertThat(handled.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            worker.stop();
        }
    }
}
