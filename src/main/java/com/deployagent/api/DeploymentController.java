package com.deployagent.api;

import com.deployagent.approval.ApprovalService;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentService;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.observability.TraceContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/deployments")
@Tag(name = "Deployments")
public class DeploymentController {

    /** Small allowance for client clock skew when a request says "now". */
    private static final Duration PAST_TOLERANCE = Duration.ofMinutes(5);
    private static final Duration MAX_SCHEDULE_AHEAD = Duration.ofDays(30);

    private final DeploymentService deploymentService;
    private final ApprovalService approvalService;
    private final DeploymentViews views;
    private final Clock clock;

    public DeploymentController(DeploymentService deploymentService, ApprovalService approvalService,
            DeploymentViews views, Clock clock) {
        this.deploymentService = deploymentService;
        this.approvalService = approvalService;
        this.views = views;
        this.clock = clock;
    }

    @PostMapping
    @Operation(summary = "Create a deployment request; assessment runs asynchronously")
    public ResponseEntity<DeploymentDetail> create(@Valid @RequestBody CreateDeploymentRequest body) {
        validateSchedule(body.scheduledFor());
        // The deployment inherits this request's trace id, so the X-Trace-Id the caller sees finds all its logs.
        DeploymentRequest created = deploymentService.create(new DeploymentService.CreateCommand(
                body.service(), body.environment(), body.commitRef(), blankToNull(body.requestedBy()),
                body.scheduledFor(), TraceContext.current()));
        return ResponseEntity.created(URI.create("/api/deployments/" + created.id()))
                .body(views.detail(created.id()));
    }

    @GetMapping
    @Operation(summary = "List deployments, newest first")
    public List<DeploymentSummary> list(
            @RequestParam(required = false) DeploymentStatus status,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return views.list(status, limit);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Status, context, assessments, policy decisions, approval tasks and audit trail")
    public DeploymentDetail get(@PathVariable UUID id) {
        return views.detail(id);
    }

    @PostMapping("/{id}/decision")
    @Operation(summary = "Approve, reject, or ask the agent a question (re-runs the assessment)")
    public DeploymentDetail decide(@PathVariable UUID id, @Valid @RequestBody DecisionRequest body) {
        approvalService.decide(id, body.toDecision());
        return views.detail(id);
    }

    // A schedule in the past would let a caller dodge the deploy-window rule, so only "now" or later is accepted.
    private void validateSchedule(Instant scheduledFor) {
        if (scheduledFor == null) {
            return;
        }
        Instant now = clock.instant();
        if (scheduledFor.isBefore(now.minus(PAST_TOLERANCE)) || scheduledFor.isAfter(now.plus(MAX_SCHEDULE_AHEAD))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "scheduledFor must be between now and " + MAX_SCHEDULE_AHEAD.toDays() + " days ahead");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
