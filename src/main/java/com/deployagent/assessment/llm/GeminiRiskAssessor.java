package com.deployagent.assessment.llm;

import com.deployagent.assessment.AssessorProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Gemini through the Google AI (API key) endpoint. Only synthetic data is sent: the free tier may train on it. */
@Component
public class GeminiRiskAssessor extends LlmRiskAssessor {

    public static final String NAME = "gemini";

    private final AssessorProperties properties;

    public GeminiRiskAssessor(AssessorProperties properties, ObjectMapper objectMapper) {
        super(NAME, properties.gemini().model(), properties, objectMapper);
        this.properties = properties;
    }

    @Override
    public boolean isConfigured() {
        return StringUtils.hasText(properties.gemini().apiKey());
    }

    @Override
    protected ChatModel createModel() {
        return GoogleAiGeminiChatModel.builder()
                .apiKey(properties.gemini().apiKey())
                .modelName(properties.gemini().model())
                .temperature(0.0)
                .timeout(properties.timeout())
                // No client-side retries: a 429 should fall back immediately rather than burn quota and time.
                .maxRetries(0)
                .build();
    }
}
