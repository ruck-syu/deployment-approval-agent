package com.deployagent.assessment;

import com.deployagent.context.ContextSnapshot;
import com.deployagent.deployment.DeploymentRequest;
import java.util.List;

/**
 * @param humanQuestions questions approvers asked via "request more info", oldest first; the latest one must be answered
 * @param toolCalls      receives every tool call the assessor makes so it can be audited
 */
public record AssessmentRequest(
        DeploymentRequest deployment,
        ContextSnapshot context,
        List<String> humanQuestions,
        ToolCallListener toolCalls) {

    public AssessmentRequest {
        humanQuestions = humanQuestions == null ? List.of() : List.copyOf(humanQuestions);
        toolCalls = toolCalls == null ? ToolCallListener.NONE : toolCalls;
    }

    public String latestQuestion() {
        return humanQuestions.isEmpty() ? null : humanQuestions.get(humanQuestions.size() - 1);
    }
}
