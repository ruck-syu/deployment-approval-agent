package com.deployagent.approval;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param timeout     how long an approver has before the task escalates
 * @param demoTimeout used instead of {@code timeout} in demo mode, so escalation is visible within a visit
 * @param approvers    escalation chain: index 0 is the primary approver, each later entry is the next backup
 * @param maxQuestions how many "request more info" rounds one deployment may have
 */
@ConfigurationProperties("app.approval")
public record ApprovalProperties(
        @DefaultValue("4h") Duration timeout,
        @DefaultValue("3m") Duration demoTimeout,
        @DefaultValue({"release-manager", "eng-lead-on-call"}) List<String> approvers,
        @DefaultValue("5") int maxQuestions) {

    public ApprovalProperties {
        if (approvers.isEmpty()) {
            throw new IllegalArgumentException("app.approval.approvers must name at least one approver");
        }
    }
}
