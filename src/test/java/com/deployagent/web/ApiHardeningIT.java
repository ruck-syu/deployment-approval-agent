package com.deployagent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deployagent.IntegrationTest;
import com.deployagent.audit.AuditEvent;
import com.deployagent.audit.AuditLog;
import com.deployagent.deployment.DeploymentRepository;
import com.deployagent.job.JobWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@TestPropertySource(properties = {
        "app.api.rate-limit.enabled=true",
        "app.api.rate-limit.capacity=2",
        "app.api.rate-limit.refill-per-minute=1",
        "app.api.cors-allowed-origins=https://demo.github.io",
        "app.api.max-body-size=2KB"})
class ApiHardeningIT extends IntegrationTest {

    private static final String PAGES = "https://demo.github.io";
    private static final String BODY = """
            {"service": "docs-portal", "environment": "DEV", "commitRef": "abc123"}
            """;

    @Autowired
    MockMvc mvc;
    @Autowired
    DeploymentRepository deployments;
    @Autowired
    AuditLog audit;
    @Autowired
    JobWorker worker;
    @Autowired
    ObjectMapper objectMapper;

    /** Buckets live as long as the Spring context, so every test writes from its own address. */
    private static MockHttpServletRequestBuilder create(String ip) {
        return post("/api/deployments").contentType(MediaType.APPLICATION_JSON).content(BODY)
                .with(request -> {
                    request.setRemoteAddr(ip);
                    return request;
                });
    }

    private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request);
    }

    @Test
    void writesBeyondTheBurstGet429WithRetryAfterAndCorsHeaders() throws Exception {
        perform(create("203.0.113.1")).andExpect(status().isCreated());
        perform(create("203.0.113.1")).andExpect(status().isCreated());

        perform(create("203.0.113.1").header(HttpHeaders.ORIGIN, PAGES))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, PAGES))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.detail", containsString("try again in 60 s")));
        assertThat(deployments.list(null, 10)).hasSize(2);
    }

    @Test
    void limitsArePerClientAndReadsAreNeverLimited() throws Exception {
        for (int i = 0; i < 2; i++) {
            perform(create("203.0.113.2")).andExpect(status().isCreated());
        }
        perform(create("203.0.113.2")).andExpect(status().isTooManyRequests());

        perform(create("203.0.113.3")).andExpect(status().isCreated());
        for (int i = 0; i < 5; i++) {
            perform(get("/api/deployments").with(request -> {
                request.setRemoteAddr("203.0.113.2");
                return request;
            })).andExpect(status().isOk());
        }
    }

    @Test
    void oversizedAndUnsizedBodiesAreRefusedBeforeParsing() throws Exception {
        String huge = "{\"service\": \"docs-portal\", \"commitRef\": \"" + "a".repeat(3000) + "\"}";
        perform(create("203.0.113.4").content(huge))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.detail", containsString("the limit is 2048")));

        perform(post("/api/deployments").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.TRANSFER_ENCODING, "chunked")
                .with(request -> {
                    request.setRemoteAddr("203.0.113.5");
                    return request;
                }))
                .andExpect(status().isLengthRequired());
        assertThat(deployments.list(null, 10)).isEmpty();
    }

    @Test
    void allowedOriginPassesPreflightAndUnknownOriginsAreRefused() throws Exception {
        perform(options("/api/deployments")
                .header(HttpHeaders.ORIGIN, PAGES)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, PAGES))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("POST")));

        perform(create("203.0.113.6").header(HttpHeaders.ORIGIN, "https://evil.example"))
                .andExpect(status().isForbidden());
        assertThat(deployments.list(null, 10)).isEmpty();

        perform(get("/actuator/health").header(HttpHeaders.ORIGIN, PAGES))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, PAGES));
    }

    @Test
    void theCallersTraceIdFollowsTheDeploymentThroughTheWorkflow() throws Exception {
        String traceId = "trace-" + UUID.randomUUID();
        String json = perform(create("203.0.113.7").header(TraceIdFilter.HEADER, traceId))
                .andExpect(status().isCreated())
                .andExpect(header().string(TraceIdFilter.HEADER, traceId))
                .andExpect(jsonPath("$.traceId").value(traceId))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(objectMapper.readTree(json).get("id").asText());

        worker.drain();

        assertThat(audit.forDeployment(id)).hasSizeGreaterThan(3).extracting(AuditEvent::traceId)
                .containsOnly(traceId);
    }

    @Test
    void malformedTraceIdsAreReplaced() throws Exception {
        String returned = perform(get("/api/deployments").header(TraceIdFilter.HEADER, "bad id\nforged-log-line"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader(TraceIdFilter.HEADER);
        assertThat(returned).isNotBlank().doesNotContain("forged");
        UUID.fromString(returned);
    }
}
