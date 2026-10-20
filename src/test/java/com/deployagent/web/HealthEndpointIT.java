package com.deployagent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deployagent.IntegrationTest;
import com.deployagent.deployment.DeploymentRepository;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.actuate.health.HealthContributorRegistry;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The uptime pinger hits /actuator/health every few minutes. If that touched Postgres, Neon could never suspend and
 * the free-tier compute hours would run out, so this proves no connection is taken.
 */
@Import(HealthEndpointIT.CountConnections.class)
class HealthEndpointIT extends IntegrationTest {

    static final AtomicInteger connections = new AtomicInteger();

    @TestConfiguration(proxyBeanMethods = false)
    static class CountConnections {
        @Bean
        static BeanPostProcessor countingDataSource() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource ds && !(bean instanceof CountingDataSource)
                            ? new CountingDataSource(ds) : bean;
                }
            };
        }
    }

    static class CountingDataSource extends DelegatingDataSource {
        CountingDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            connections.incrementAndGet();
            return super.getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            connections.incrementAndGet();
            return super.getConnection(username, password);
        }
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    HealthContributorRegistry healthContributors;
    @Autowired
    DeploymentRepository deployments;

    @Test
    void healthIsUpWithoutTouchingTheDatabase() throws Exception {
        int before = connections.get();
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/actuator/health"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"))
                    .andExpect(jsonPath("$.components").doesNotExist());
        }
        assertThat(connections.get()).isEqualTo(before);
        assertThat(healthContributors.getContributor("db")).isNull();

        // Guard against a vacuous pass: the counter does see ordinary database access.
        deployments.findById(UUID.randomUUID());
        assertThat(connections.get()).isGreaterThan(before);
    }
}
