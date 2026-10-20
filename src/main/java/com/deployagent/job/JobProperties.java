package com.deployagent.job;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param workerEnabled            turn off in tests that drive {@link JobWorker#processNextJob()} by hand
 * @param minPoll                  shortest sleep between polls when idle
 * @param maxIdle                  longest sleep when no job is due; kept above Neon's 5 minute
 *                                 auto-suspend so an idle demo does not keep the database awake
 * @param lease                    a RUNNING job older than this is assumed dead and can be reclaimed
 * @param retryBackoff             base delay, doubled per attempt
 * @param reclaimRunningOnStartup  single-instance deploys: any RUNNING job at boot belongs to a dead process
 */
@ConfigurationProperties("app.jobs")
public record JobProperties(
        @DefaultValue("true") boolean workerEnabled,
        @DefaultValue("500ms") Duration minPoll,
        @DefaultValue("10m") Duration maxIdle,
        @DefaultValue("5m") Duration lease,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("2s") Duration retryBackoff,
        @DefaultValue("true") boolean reclaimRunningOnStartup) {
}
