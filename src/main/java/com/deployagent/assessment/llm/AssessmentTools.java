package com.deployagent.assessment.llm;

import com.deployagent.assessment.AssessmentRequest;
import com.deployagent.context.ContextSnapshot;
import com.deployagent.context.DiffSummary;
import com.deployagent.context.Incident;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The four context tools as the model sees them. They answer from the snapshot the context gatherer already
 * persisted, so the model reasons over exactly the facts the policy engine will check, and a tool call costs
 * nothing. Each tool only answers for the deployment under review; any other id or service is refused.
 */
final class AssessmentTools {

    static final String GET_DIFF = "getDiff";
    static final String GET_TEST_RESULTS = "getTestResults";
    static final String GET_RECENT_INCIDENTS = "getRecentIncidents";
    static final String GET_SERVICE_TIER = "getServiceTier";
    static final int MAX_FILES_LISTED = 50;

    static final List<ToolSpecification> SPECIFICATIONS = List.of(
            tool(GET_DIFF, "Files changed, lines added/removed and sensitive paths (payments, auth, migrations)",
                    "deploymentId"),
            tool(GET_TEST_RESULTS, "Test pass/fail/skip counts and coverage delta for the commit", "deploymentId"),
            tool(GET_RECENT_INCIDENTS, "Incidents for the service in the last 30 days, newest first", "service"),
            tool(GET_SERVICE_TIER, "Criticality tier of the service: 1 (most critical) to 3", "service"));

    private final AssessmentRequest request;
    private final ObjectMapper objectMapper;

    AssessmentTools(AssessmentRequest request, ObjectMapper objectMapper) {
        this.request = request;
        this.objectMapper = objectMapper;
    }

    private static ToolSpecification tool(String name, String description, String argument) {
        return ToolSpecification.builder()
                .name(name)
                .description(description)
                .parameters(JsonObjectSchema.builder().addStringProperty(argument).required(argument).build())
                .build();
    }

    /** Returns the tool result as JSON; failures are returned to the model as {@code {"error": ...}}. */
    String execute(String tool, String argumentsJson) {
        ContextSnapshot context = request.context();
        if (context == null) {
            return error("Context has not been gathered for this deployment");
        }
        String deploymentId = request.deployment().id().toString();
        String service = request.deployment().service();
        return switch (tool) {
            case GET_DIFF -> forArgument(argumentsJson, "deploymentId", deploymentId, () -> diff(context.diff()));
            case GET_TEST_RESULTS -> forArgument(argumentsJson, "deploymentId", deploymentId, context::tests);
            case GET_RECENT_INCIDENTS -> forArgument(argumentsJson, "service", service,
                    () -> context.recentIncidents().stream().map(AssessmentTools::incident).toList());
            case GET_SERVICE_TIER -> forArgument(argumentsJson, "service", service, context::serviceInfo);
            default -> error("Unknown tool " + tool);
        };
    }

    private String forArgument(String argumentsJson, String name, String expected,
            Supplier<Object> result) {
        String actual = argument(argumentsJson, name);
        if (actual == null) {
            return error("Missing argument " + name);
        }
        if (!actual.equals(expected)) {
            return error("Only %s %s can be inspected in this assessment".formatted(name, expected));
        }
        return json(result.get());
    }

    private String argument(String argumentsJson, String name) {
        try {
            JsonNode node = objectMapper.readTree(argumentsJson == null || argumentsJson.isBlank() ? "{}"
                    : argumentsJson);
            JsonNode value = node.get(name);
            return value == null || !value.isTextual() ? null : value.asText().strip();
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static Map<String, Object> diff(DiffSummary diff) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("available", diff.available());
        result.put("filesChanged", diff.filesChanged());
        result.put("linesAdded", diff.linesAdded());
        result.put("linesRemoved", diff.linesRemoved());
        // Large diffs would cost tokens without helping; the counts and sensitive paths carry the signal.
        result.put("files", diff.files().subList(0, Math.min(MAX_FILES_LISTED, diff.files().size())));
        result.put("filesOmitted", Math.max(0, diff.files().size() - MAX_FILES_LISTED));
        result.put("sensitivePaths", diff.sensitivePaths());
        return result;
    }

    private static Map<String, Object> incident(Incident i) {
        return Map.of("id", i.id(), "severity", i.severity(), "title", i.title(),
                "occurredAt", i.occurredAt().toString());
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return error("Could not serialise the result");
        }
    }

    private String error(String message) {
        return json(Map.of("error", message));
    }
}
