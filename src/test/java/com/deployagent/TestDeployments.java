package com.deployagent;

import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.Environment;
import java.time.Instant;

/** Small helpers shared by integration tests. */
public final class TestDeployments {

    /** Tuesday 11:00 IST: outside the default freeze window and in the past, so tests deploy immediately. */
    public static final Instant SAFE_SLOT = Instant.parse("2026-01-06T05:30:00Z");
    /** Friday 17:30 IST, inside the default freeze window. */
    public static final Instant FRIDAY_EVENING = Instant.parse("2026-01-09T12:00:00Z");
    /** Seeded fixture touching payments code and a migration; the rule-based assessor scores it HIGH. */
    public static final String RISKY_PAYMENTS_COMMIT = "demo/payments-api#202";

    private TestDeployments() {
    }

    public static DeploymentRequest create(DeploymentService service, String serviceName, Environment env,
            String commitRef) {
        return create(service, serviceName, env, commitRef, SAFE_SLOT);
    }

    public static DeploymentRequest create(DeploymentService service, String serviceName, Environment env,
            String commitRef, Instant scheduledFor) {
        return service.create(new DeploymentService.CreateCommand(serviceName, env, commitRef, "test-user",
                scheduledFor, null));
    }
}
