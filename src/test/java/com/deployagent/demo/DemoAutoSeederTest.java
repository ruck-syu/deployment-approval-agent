package com.deployagent.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.PolicyOutcome;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DemoAutoSeederTest {

    final DeploymentRepository deployments = mock(DeploymentRepository.class);
    final DemoSeeder seeder = mock(DemoSeeder.class);

    @Test
    void seedsAnEmptyDatabase() {
        when(deployments.isEmpty()).thenReturn(true);
        when(seeder.seed()).thenReturn(List.of(new DemoSeeder.SeededScenario("docs", "Docs fix", "story",
                PolicyOutcome.AUTO_APPROVE, UUID.randomUUID(), "docs-portal", Environment.DEV, null)));

        assertThat(autoSeeder(true, true).seedIfEmpty()).isEqualTo(1);
        verify(seeder).seed();
    }

    @Test
    void neverSeedsOnceDeploymentsExist() {
        when(deployments.isEmpty()).thenReturn(false);

        assertThat(autoSeeder(true, true).seedIfEmpty()).isZero();
        verifyNoInteractions(seeder);
    }

    @Test
    void offUnlessDemoModeAndAutoSeedAreBothOn() {
        when(deployments.isEmpty()).thenReturn(true);

        assertThat(autoSeeder(true, false).seedIfEmpty()).isZero();
        assertThat(autoSeeder(false, true).seedIfEmpty()).isZero();
        verifyNoInteractions(seeder);
    }

    DemoAutoSeeder autoSeeder(boolean demoMode, boolean autoSeed) {
        return new DemoAutoSeeder(new DemoProperties(demoMode, autoSeed), deployments, seeder);
    }
}
