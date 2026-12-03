package com.deployagent.demo;

import com.deployagent.deployment.DeploymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Seeds the demo scenarios on the first start against an empty database, so someone opening a fresh
 * {@code docker compose up} or hosted demo sees deployments instead of an empty table. It never seeds again once
 * any deployment exists, so restarts don't pile up duplicates.
 */
@Component
public class DemoAutoSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoAutoSeeder.class);

    private final DemoProperties demo;
    private final DeploymentRepository deployments;
    private final DemoSeeder seeder;

    public DemoAutoSeeder(DemoProperties demo, DeploymentRepository deployments, DemoSeeder seeder) {
        this.demo = demo;
        this.deployments = deployments;
        this.seeder = seeder;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        try {
            seedIfEmpty();
        } catch (Exception e) {
            // The "Load demo scenarios" button still works; a failed seed must not take the app down.
            log.warn("Demo auto-seed failed", e);
        }
    }

    /** Returns the number of scenarios created, 0 when disabled or the database already has deployments. */
    public int seedIfEmpty() {
        if (!demo.enabled() || !demo.autoSeed() || !deployments.isEmpty()) {
            return 0;
        }
        int seeded = seeder.seed().size();
        log.info("Demo mode: seeded {} demo scenarios into an empty database", seeded);
        return seeded;
    }
}
