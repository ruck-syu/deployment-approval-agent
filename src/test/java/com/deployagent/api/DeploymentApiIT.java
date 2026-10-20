package com.deployagent.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deployagent.IntegrationTest;
import com.deployagent.TestDeployments;
import com.deployagent.job.JobWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

class DeploymentApiIT extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JobWorker worker;
    @Autowired
    ObjectMapper objectMapper;

    private ResultActions postJson(String url, String body) throws Exception {
        return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Next Tuesday 11:00 IST, so outcomes don't depend on whether the suite runs on a Friday evening. */
    private static String nextSafeSlot() {
        return ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).with(TemporalAdjusters.next(DayOfWeek.TUESDAY))
                .withHour(11).withMinute(0).toInstant().toString();
    }

    private String createDeployment(String service, String env) throws Exception {
        return createDeployment(service, env, "abc123");
    }

    /** A HIGH-risk staging change, so only the risk rule fires. */
    private String createRiskyDeployment() throws Exception {
        return createDeployment("payments-api", "STAGING", TestDeployments.RISKY_PAYMENTS_COMMIT);
    }

    private String createDeployment(String service, String env, String commitRef) throws Exception {
        String json = postJson("/api/deployments", """
                {"service": "%s", "environment": "%s", "commitRef": "%s", "requestedBy": "alice",
                 "scheduledFor": "%s"}
                """.formatted(service, env, commitRef, nextSafeSlot()))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode node = objectMapper.readTree(json);
        return node.get("id").asText();
    }

    @Test
    void createReturns201WithLocationAndQueuesTheWork() throws Exception {
        postJson("/api/deployments", """
                {"service": "docs-portal", "environment": "DEV", "commitRef": "acme/docs#42"}
                """)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/api/deployments/")))
                .andExpect(jsonPath("$.status").value("RECEIVED"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.auditTrail[0].type").value("DEPLOYMENT_CREATED"));
    }

    @Test
    void invalidCreateRequestsReturnProblemDetailsWithFieldErrors() throws Exception {
        postJson("/api/deployments", """
                {"service": "Payments API!", "commitRef": "", "requestedBy": "<script>"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", containsString("application/problem+json")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("service")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("environment")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("commitRef")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("requestedBy")));
    }

    @Test
    void oversizedFieldsAreRejected() throws Exception {
        postJson("/api/deployments", """
                {"service": "docs", "environment": "DEV", "commitRef": "%s"}
                """.formatted("a".repeat(201)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("commitRef"));
    }

    @Test
    void unknownEnvironmentAndMalformedJsonAreBadRequests() throws Exception {
        postJson("/api/deployments", """
                {"service": "docs", "environment": "MOON", "commitRef": "abc"}
                """).andExpect(status().isBadRequest());
        postJson("/api/deployments", "{not json").andExpect(status().isBadRequest());
    }

    @Test
    void scheduleInThePastIsRejectedSoTheDeployWindowCannotBeDodged() throws Exception {
        String lastWeek = Instant.now().minus(7, ChronoUnit.DAYS).toString();
        postJson("/api/deployments", """
                {"service": "docs", "environment": "DEV", "commitRef": "abc", "scheduledFor": "%s"}
                """.formatted(lastWeek))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("scheduledFor")));
    }

    @Test
    void unknownDeploymentIs404AndBadIdIs400() throws Exception {
        mvc.perform(get("/api/deployments/00000000-0000-0000-0000-000000000000"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Not found"));
        mvc.perform(get("/api/deployments/not-a-uuid")).andExpect(status().isBadRequest());
    }

    @Test
    void listIsNewestFirstWithLatestRiskAndOutcome() throws Exception {
        createDeployment("docs-portal", "DEV");
        createRiskyDeployment();
        worker.drain();

        mvc.perform(get("/api/deployments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].service").value("payments-api"))
                .andExpect(jsonPath("$[0].status").value("AWAITING_APPROVAL"))
                .andExpect(jsonPath("$[0].riskLevel").value("HIGH"))
                .andExpect(jsonPath("$[0].policyOutcome").value("NEEDS_HUMAN"))
                .andExpect(jsonPath("$[1].policyOutcome").value("AUTO_APPROVE"));

        mvc.perform(get("/api/deployments").param("status", "AWAITING_APPROVAL"))
                .andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(get("/api/deployments").param("limit", "500")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/deployments").param("status", "NOPE")).andExpect(status().isBadRequest());
    }

    @Test
    void detailShowsAssessmentPolicyApprovalAndAuditTrail() throws Exception {
        String id = createRiskyDeployment();
        worker.drain();

        mvc.perform(get("/api/deployments/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_APPROVAL"))
                .andExpect(jsonPath("$.assessments", hasSize(1)))
                .andExpect(jsonPath("$.assessments[0].assessment.reasons").isArray())
                .andExpect(jsonPath("$.policyDecisions[0].firedRules[0].ruleId").value("risk-threshold"))
                .andExpect(jsonPath("$.pendingApproval.assignee").value("release-manager"))
                .andExpect(jsonPath("$.auditTrail[*].type", hasItem("POLICY_EVALUATED")));
    }

    @Test
    void approvingViaTheApiMovesTheDeploymentOnAndASecondDecisionConflicts() throws Exception {
        String id = createRiskyDeployment();
        worker.drain();

        postJson("/api/deployments/" + id + "/decision", """
                {"action": "APPROVE", "approver": "alice", "comment": "Looks fine"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.pendingApproval").doesNotExist());

        postJson("/api/deployments/" + id + "/decision", """
                {"action": "REJECT", "approver": "bob", "comment": "Wait"}
                """)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("not awaiting approval")));
    }

    @Test
    void requestInfoViaTheApiReturnsToAssessing() throws Exception {
        String id = createRiskyDeployment();
        worker.drain();

        postJson("/api/deployments/" + id + "/decision", """
                {"action": "REQUEST_INFO", "approver": "alice", "comment": "What changed in the refund path?"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSESSING"));
        worker.drain();

        mvc.perform(get("/api/deployments/" + id))
                .andExpect(jsonPath("$.status").value("AWAITING_APPROVAL"))
                .andExpect(jsonPath("$.assessments[1].humanQuestion").value("What changed in the refund path?"));
    }

    @Test
    void invalidDecisionsAreBadRequests() throws Exception {
        String id = createRiskyDeployment();
        worker.drain();

        postJson("/api/deployments/" + id + "/decision", """
                {"action": "REJECT", "approver": "alice"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].message", containsString("comment is required")));
        postJson("/api/deployments/" + id + "/decision", """
                {"action": "YOLO", "approver": "alice"}
                """).andExpect(status().isBadRequest());
        postJson("/api/deployments/" + id + "/decision", """
                {"action": "APPROVE"}
                """).andExpect(status().isBadRequest());
        postJson("/api/deployments/" + id + "/decision", """
                {"action": "REQUEST_INFO", "approver": "alice", "comment": "%s"}
                """.formatted("x".repeat(1001))).andExpect(status().isBadRequest());
    }

    @Test
    void decisionOnUnknownDeploymentIs404() throws Exception {
        postJson("/api/deployments/00000000-0000-0000-0000-000000000000/decision", """
                {"action": "APPROVE", "approver": "alice"}
                """).andExpect(status().isNotFound());
    }

    @Test
    void openApiDocumentIsServed() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/deployments/{id}/decision']").exists());
    }
}
