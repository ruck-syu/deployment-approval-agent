package com.deployagent.deployment;

import com.deployagent.audit.AuditEventType;
import com.deployagent.audit.AuditLog;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** All status changes go through here: validate against the state machine, compare-and-set, audit. */
@Service
public class TransitionService {

    private final DeploymentRepository deployments;
    private final AuditLog audit;
    private final Clock clock;

    public TransitionService(DeploymentRepository deployments, AuditLog audit, Clock clock) {
        this.deployments = deployments;
        this.audit = audit;
        this.clock = clock;
    }

    public void transition(UUID id, DeploymentStatus from, DeploymentStatus to, String actor, String reason) {
        DeploymentStateMachine.validate(from, to);
        if (!deployments.updateStatus(id, from, to, clock.instant())) {
            throw new ConcurrentTransitionException(id, from, to);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", from);
        payload.put("to", to);
        if (reason != null) {
            payload.put("reason", reason);
        }
        audit.record(id, AuditEventType.STATE_CHANGED, actor, payload);
    }
}
