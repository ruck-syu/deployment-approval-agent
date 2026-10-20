package com.deployagent.api;

import com.deployagent.deployment.Environment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public record CreateDeploymentRequest(
        @Schema(example = "payments-api")
        @NotBlank @Size(max = 63) @Pattern(regexp = "[a-z][a-z0-9-]*", message = "lower-case letters, digits and '-'")
        String service,

        @NotNull
        Environment environment,

        @Schema(description = "Commit SHA, branch, or owner/repo#PR", example = "demo-safe-docs")
        @NotBlank @Size(max = 200) @Pattern(regexp = "[A-Za-z0-9._/#@-]+", message = "letters, digits and ._/#@-")
        String commitRef,

        @Schema(example = "alice")
        @Size(max = 100) @Pattern(regexp = "[A-Za-z0-9._@ -]*", message = "letters, digits and ._@- only")
        String requestedBy,

        @Schema(description = "When the deploy should run; defaults to now. Used by the deploy-window rule.")
        Instant scheduledFor) {
}
