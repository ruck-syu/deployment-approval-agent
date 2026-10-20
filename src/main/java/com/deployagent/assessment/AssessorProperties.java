package com.deployagent.assessment;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param provider         {@code rule-based}, {@code gemini} or {@code ollama}
 * @param promptVersion    name of the system prompt under {@code classpath:prompts/}, stored with each assessment
 * @param timeout          hard limit for one whole LLM assessment, tool rounds and retry included
 * @param dailyLlmCallCap  LLM calls allowed per UTC day across all assessments; beyond it the rule-based assessor
 *                         is used. Counted from stored assessments so a restart does not reset it.
 * @param maxToolRounds    tool-calling round trips allowed before the model must answer
 */
@ConfigurationProperties("app.assessor")
public record AssessorProperties(
        @DefaultValue(RuleBasedRiskAssessor.NAME) String provider,
        @DefaultValue("risk-assessment-v1") String promptVersion,
        @DefaultValue("45s") Duration timeout,
        @DefaultValue("200") int dailyLlmCallCap,
        @DefaultValue("6") int maxToolRounds,
        @DefaultValue Gemini gemini,
        @DefaultValue Ollama ollama) {

    /** @param apiKey blank means Gemini is not configured and every assessment falls back */
    public record Gemini(String apiKey, @DefaultValue("gemini-2.5-flash") String model) {
    }

    public record Ollama(@DefaultValue("http://localhost:11434") String baseUrl,
            @DefaultValue("llama3.1") String model) {
    }
}
