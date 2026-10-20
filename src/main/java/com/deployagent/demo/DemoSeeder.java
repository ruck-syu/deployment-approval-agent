package com.deployagent.demo;

import com.deployagent.context.mock.MockContextStore;
import com.deployagent.context.mock.MockContextStore.DemoScenario;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.PolicyOutcome;
import com.deployagent.policy.PolicyProperties;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates one deployment request per fixture scenario; the normal workflow then processes them. */
@Service
public class DemoSeeder {

    public static final String SEEDED_BY = "demo-seed";
    static final LocalTime FRIDAY_EVENING = LocalTime.of(17, 30);

    public record SeededScenario(String key, String title, String story, PolicyOutcome expectedOutcome,
            UUID deploymentId, String service, Environment environment, Instant scheduledFor) {
    }

    private final MockContextStore store;
    private final DeploymentService deployments;
    private final PolicyProperties policy;
    private final Clock clock;

    public DemoSeeder(MockContextStore store, DeploymentService deployments, PolicyProperties policy, Clock clock) {
        this.store = store;
        this.deployments = deployments;
        this.policy = policy;
        this.clock = clock;
    }

    @Transactional
    public List<SeededScenario> seed() {
        return store.scenarios().stream().map(this::create).toList();
    }

    private SeededScenario create(DemoScenario s) {
        DeploymentRequest d = deployments.create(new DeploymentService.CreateCommand(
                s.service(), s.environment(), s.commitRef(), SEEDED_BY, scheduleFor(s.schedule()), null));
        return new SeededScenario(s.key(), s.title(), s.story(), s.expectedOutcome(), d.id(), d.service(),
                d.environment(), d.scheduledFor());
    }

    /**
     * "NOW" really is now, so seeding on a Friday evening sends every scenario to a human. That is the policy
     * working as configured, not a bug in the fixtures.
     */
    private Instant scheduleFor(MockContextStore.Schedule schedule) {
        return switch (schedule) {
            case NOW -> null;
            case NEXT_FRIDAY_EVENING -> ZonedDateTime.now(clock.withZone(policy.timezone()))
                    .with(TemporalAdjusters.next(DayOfWeek.FRIDAY))
                    .with(FRIDAY_EVENING)
                    .toInstant();
        };
    }
}
