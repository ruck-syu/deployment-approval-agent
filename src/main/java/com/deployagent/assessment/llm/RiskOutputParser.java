package com.deployagent.assessment.llm;

import com.deployagent.assessment.RiskLevel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

/**
 * Validates a model reply against the output schema in the prompt:
 * <pre>{"riskScore": 0..1, "level": "LOW|MEDIUM|HIGH", "reasons": [1..8 strings], "confidence": 0..1,
 *  "questionAnswer": string, required only when an approver asked a question}</pre>
 * Unknown fields are ignored. Anything else that does not match is rejected so it can be retried or replaced
 * by the fallback, never guessed at.
 */
public class RiskOutputParser {

    static final int MAX_REASONS = 8;
    static final int MAX_REASON_LENGTH = 300;
    static final int MAX_ANSWER_LENGTH = 1500;

    public record ParsedOutput(double riskScore, RiskLevel level, List<String> reasons, double confidence,
            String questionAnswer) {
    }

    private final ObjectMapper objectMapper;

    public RiskOutputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ParsedOutput parse(String reply, boolean questionAsked) {
        if (reply == null || reply.isBlank()) {
            throw new UnparseableOutputException("reply was empty");
        }
        JsonNode root = readObject(reply);
        double riskScore = unitInterval(root, "riskScore");
        double confidence = unitInterval(root, "confidence");
        RiskLevel level = level(root.get("level"));

        JsonNode reasonsNode = root.get("reasons");
        if (reasonsNode == null || !reasonsNode.isArray() || reasonsNode.isEmpty()) {
            throw new UnparseableOutputException("reasons must be a non-empty array of strings");
        }
        if (reasonsNode.size() > MAX_REASONS) {
            throw new UnparseableOutputException("reasons must have at most " + MAX_REASONS + " entries");
        }
        List<String> reasons = new ArrayList<>();
        for (JsonNode reason : reasonsNode) {
            if (!reason.isTextual() || reason.asText().isBlank()) {
                throw new UnparseableOutputException("every reason must be a non-blank string");
            }
            reasons.add(truncate(reason.asText().strip(), MAX_REASON_LENGTH));
        }

        String answer = null;
        if (questionAsked) {
            JsonNode answerNode = root.get("questionAnswer");
            if (answerNode == null || !answerNode.isTextual() || answerNode.asText().isBlank()) {
                throw new UnparseableOutputException("questionAnswer is required because an approver asked a question");
            }
            answer = truncate(answerNode.asText().strip(), MAX_ANSWER_LENGTH);
        }
        return new ParsedOutput(riskScore, level, reasons, confidence, answer);
    }

    /** Models often wrap JSON in a Markdown fence or a sentence; take the outermost object and nothing else. */
    private JsonNode readObject(String reply) {
        int start = reply.indexOf('{');
        int end = reply.lastIndexOf('}');
        if (start < 0 || end < start) {
            throw new UnparseableOutputException("reply did not contain a JSON object");
        }
        try {
            JsonNode node = objectMapper.readTree(reply.substring(start, end + 1));
            if (!node.isObject()) {
                throw new UnparseableOutputException("reply was not a JSON object");
            }
            return node;
        } catch (JsonProcessingException e) {
            throw new UnparseableOutputException("reply was not valid JSON: " + e.getOriginalMessage());
        }
    }

    private static double unitInterval(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isNumber()) {
            throw new UnparseableOutputException(field + " must be a number");
        }
        double value = node.asDouble();
        if (value < 0 || value > 1 || Double.isNaN(value)) {
            throw new UnparseableOutputException(field + " must be between 0 and 1, was " + value);
        }
        return value;
    }

    private static RiskLevel level(JsonNode node) {
        if (node != null && node.isTextual()) {
            for (RiskLevel level : RiskLevel.values()) {
                if (level.name().equals(node.asText())) {
                    return level;
                }
            }
        }
        throw new UnparseableOutputException("level must be one of LOW, MEDIUM, HIGH");
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}
