package com.deployagent.api;

import com.deployagent.approval.HumanDecision;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record DecisionRequest(
        @NotNull
        HumanDecision.Action action,

        @Schema(description = "Required for REJECT and REQUEST_INFO; for REQUEST_INFO this is the question for the agent")
        @Size(max = 1000)
        String comment,

        @Schema(example = "release-manager")
        @NotBlank @Size(max = 100) @Pattern(regexp = "[A-Za-z0-9._@ -]+", message = "letters, digits and ._@- only")
        String approver) {

    @AssertTrue(message = "comment is required for REJECT and REQUEST_INFO")
    @Schema(hidden = true)
    public boolean isCommentPresentWhenRequired() {
        return action == null || action == HumanDecision.Action.APPROVE || (comment != null && !comment.isBlank());
    }

    public HumanDecision toDecision() {
        return new HumanDecision(action, comment == null || comment.isBlank() ? null : comment.strip(), approver.strip());
    }
}
