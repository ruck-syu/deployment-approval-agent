package com.deployagent.assessment.llm;

import com.deployagent.assessment.AssessorProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import java.time.Duration;

/** An LLM assessor backed by a {@link ScriptedChatModel}, with the real prompt, tools, parser and retry logic. */
public class FakeLlmAssessor extends LlmRiskAssessor {

    public static final String NAME = "fake";

    private final ChatModel model;
    private final boolean configured;

    public FakeLlmAssessor(ChatModel model, AssessorProperties properties, boolean configured) {
        super(NAME, "fake-model", properties, new ObjectMapper());
        this.model = model;
        this.configured = configured;
    }

    public static AssessorProperties properties(String provider, Duration timeout, int dailyCap) {
        return new AssessorProperties(provider, "risk-assessment-v1", timeout, dailyCap, 6,
                new AssessorProperties.Gemini("", "gemini-test"),
                new AssessorProperties.Ollama("http://localhost:11434", "llama-test"));
    }

    @Override
    public boolean isConfigured() {
        return configured;
    }

    @Override
    protected ChatModel createModel() {
        return model;
    }
}
