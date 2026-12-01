package com.deployagent.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.IntegrationTest;
import com.deployagent.deployment.DeploymentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "app.demo.auto-seed=true")
class DemoAutoSeedIT extends IntegrationTest {

    @Autowired
    DemoAutoSeeder autoSeeder;
    @Autowired
    DeploymentRepository deployments;

    @Test
    void seedsOnlyAnEmptyDatabase() {
        assertThat(deployments.isEmpty()).isTrue();

        assertThat(autoSeeder.seedIfEmpty()).isEqualTo(6);
        assertThat(deployments.isEmpty()).isFalse();

        // A restart against the same database must not add a second set.
        assertThat(autoSeeder.seedIfEmpty()).isZero();
        assertThat(deployments.list(null, 100)).hasSize(6);
    }
}
