package com.deployagent.deployment;

import static com.deployagent.deployment.DeploymentStatus.*;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The single source of truth for which status changes are legal.
 *
 * <pre>
 * RECEIVED -> GATHERING_CONTEXT -> ASSESSING -> AWAITING_APPROVAL -> APPROVED / REJECTED
 *                                     |    ^           |
 *                                     |    +-----------+  (human asked for more info: re-assess)
 *                                     +-> APPROVED / REJECTED  (policy auto-approved / auto-rejected)
 * APPROVED -> DEPLOYING -> DONE / FAILED
 * </pre>
 *
 * FAILED is reachable from the automated processing states when a step fails permanently.
 * AWAITING_APPROVAL can never move to FAILED or APPROVED without a human: timeouts escalate, they don't decide.
 */
public final class DeploymentStateMachine {

    private static final Map<DeploymentStatus, Set<DeploymentStatus>> ALLOWED = new EnumMap<>(DeploymentStatus.class);

    static {
        ALLOWED.put(RECEIVED, EnumSet.of(GATHERING_CONTEXT, FAILED));
        ALLOWED.put(GATHERING_CONTEXT, EnumSet.of(ASSESSING, FAILED));
        ALLOWED.put(ASSESSING, EnumSet.of(AWAITING_APPROVAL, APPROVED, REJECTED, FAILED));
        ALLOWED.put(AWAITING_APPROVAL, EnumSet.of(APPROVED, REJECTED, ASSESSING));
        ALLOWED.put(APPROVED, EnumSet.of(DEPLOYING, FAILED));
        ALLOWED.put(DEPLOYING, EnumSet.of(DONE, FAILED));
        ALLOWED.put(REJECTED, EnumSet.noneOf(DeploymentStatus.class));
        ALLOWED.put(DONE, EnumSet.noneOf(DeploymentStatus.class));
        ALLOWED.put(FAILED, EnumSet.noneOf(DeploymentStatus.class));
    }

    private DeploymentStateMachine() {
    }

    public static boolean canTransition(DeploymentStatus from, DeploymentStatus to) {
        return ALLOWED.get(from).contains(to);
    }

    public static void validate(DeploymentStatus from, DeploymentStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateTransitionException(from, to);
        }
    }

    public static Set<DeploymentStatus> allowedFrom(DeploymentStatus from) {
        return Collections.unmodifiableSet(ALLOWED.get(from));
    }
}
