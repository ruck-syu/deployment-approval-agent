package com.deployagent.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.Environment;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class AuditLogIT extends IntegrationTest {

    @Autowired
    AuditLog audit;
    @Autowired
    DeploymentService deploymentService;

    @Test
    void recordsEventsInOrderWithJsonPayload() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "orders-api", Environment.DEV, "abc");
        audit.record(d.id(), AuditEventType.HUMAN_DECISION, AuditLog.human("alice"), Map.of("action", "APPROVE"));

        var events = audit.forDeployment(d.id());

        assertThat(events).extracting(AuditEvent::type)
                .containsExactly(AuditEventType.DEPLOYMENT_CREATED, AuditEventType.HUMAN_DECISION);
        assertThat(events.get(1).payload().get("action").asText()).isEqualTo("APPROVE");
        assertThat(events.get(1).actor()).isEqualTo("human:alice");
    }

    @Test
    void databaseRejectsUpdatesAndDeletes() {
        DeploymentRequest d = TestDeployments.create(deploymentService, "orders-api", Environment.DEV, "abc");

        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_event SET actor = 'mallory'").update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_event").update())
                .hasMessageContaining("append-only");
        assertThat(audit.forDeployment(d.id())).hasSize(1);
    }
}
