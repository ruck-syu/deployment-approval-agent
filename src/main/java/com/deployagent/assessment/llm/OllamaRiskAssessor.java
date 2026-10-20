package com.deployagent.assessment.llm;

import com.deployagent.assessment.AssessorProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** A local model for development; it needs a tool-calling model such as llama3.1 or qwen2.5. */
@Component
public class OllamaRiskAssessor extends LlmRiskAssessor {

    public static final String NAME = "ollama";

    private final AssessorProperties properties;

    public OllamaRiskAssessor(AssessorProperties properties, ObjectMapper objectMapper) {
        super(NAME, properties.ollama().model(), properties, objectMapper);
        this.properties = properties;
    }

    @Override
    public boolean isConfigured() {
        return StringUtils.hasText(properties.ollama().baseUrl());
    }

    @Override
    protected ChatModel createModel() {
        return OllamaChatModel.builder()
                .maxRetries(0)
                .baseUrl(properties.ollama().baseUrl())
                .modelName(properties.ollama().model())
                .temperature(0.0)
                .timeout(properties.timeout())
                .build();
    }
}
