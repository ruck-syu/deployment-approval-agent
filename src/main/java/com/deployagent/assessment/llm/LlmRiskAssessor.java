package com.deployagent.assessment.llm;

import com.deployagent.assessment.AssessmentMetadata;
import com.deployagent.assessment.AssessmentRequest;
import com.deployagent.assessment.AssessorProperties;
import com.deployagent.assessment.RiskAssessment;
import com.deployagent.assessment.RiskAssessor;
import com.deployagent.deployment.DeploymentRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.ClassPathResource;

/**
 * Tool-calling LLM assessor shared by the Gemini and Ollama implementations, which only differ in how the
 * {@link ChatModel} is built. The model gathers facts through {@link AssessmentTools}, then must reply with JSON
 * that {@link RiskOutputParser} accepts; one invalid reply gets one corrective retry before giving up.
 *
 * <p>Failures are thrown, not hidden: the {@code GuardedRiskAssessor} turns them into a recorded fallback.
 */
public abstract class LlmRiskAssessor implements RiskAssessor {

    private static final int ATTEMPTS = 2;

    private final String name;
    private final String configuredModel;
    private final String promptVersion;
    private final String systemPrompt;
    private final int maxToolRounds;
    private final ObjectMapper objectMapper;
    private final RiskOutputParser parser;
    private volatile ChatModel model;

    protected LlmRiskAssessor(String name, String configuredModel, AssessorProperties properties,
            ObjectMapper objectMapper) {
        this.name = name;
        this.configuredModel = configuredModel;
        this.promptVersion = properties.promptVersion();
        this.systemPrompt = loadPrompt(properties.promptVersion());
        this.maxToolRounds = properties.maxToolRounds();
        this.objectMapper = objectMapper;
        this.parser = new RiskOutputParser(objectMapper);
    }

    /** False when required settings (such as an API key) are missing; the assessor is then never called. */
    public abstract boolean isConfigured();

    protected abstract ChatModel createModel();

    @Override
    public String name() {
        return name;
    }

    public String configuredModel() {
        return configuredModel;
    }

    public String promptVersion() {
        return promptVersion;
    }

    @Override
    public RiskAssessment assess(AssessmentRequest request) {
        return assess(request, new LlmRun());
    }

    public RiskAssessment assess(AssessmentRequest request, LlmRun run) {
        long start = System.nanoTime();
        AssessmentTools tools = new AssessmentTools(request, objectMapper);
        List<ChatMessage> messages = new ArrayList<>(List.of(
                SystemMessage.from(systemPrompt), UserMessage.from(userPrompt(request))));
        boolean questionAsked = request.latestQuestion() != null;
        String rejection = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            String reply = converse(messages, tools, request, run);
            try {
                RiskOutputParser.ParsedOutput out = parser.parse(reply, questionAsked);
                run.recordReply(attempt, reply, null);
                return new RiskAssessment(out.riskScore(), out.level(), out.reasons(), out.confidence(),
                        out.questionAnswer(), new AssessmentMetadata(name, name,
                                run.modelName() != null ? run.modelName() : configuredModel, promptVersion,
                                run.inputTokens(), run.outputTokens(), run.calls(), false, null,
                                (System.nanoTime() - start) / 1_000_000));
            } catch (UnparseableOutputException e) {
                rejection = e.getMessage();
                run.recordReply(attempt, reply, rejection);
                messages.add(UserMessage.from("Your reply was rejected: " + rejection
                        + ". Reply again with only the JSON object described in your instructions."));
            }
        }
        throw new UnparseableOutputException("Invalid output after %d attempts: %s".formatted(ATTEMPTS, rejection));
    }

    /** Runs tool calls until the model produces a text reply. */
    private String converse(List<ChatMessage> messages, AssessmentTools tools, AssessmentRequest request,
            LlmRun run) {
        for (int round = 0; round < maxToolRounds; round++) {
            run.callStarted();
            ChatResponse response = model().chat(ChatRequest.builder()
                    .messages(messages)
                    .toolSpecifications(AssessmentTools.SPECIFICATIONS)
                    .build());
            run.recordUsage(response.tokenUsage(), response.modelName());
            AiMessage ai = response.aiMessage();
            messages.add(ai);
            if (!ai.hasToolExecutionRequests()) {
                return ai.text();
            }
            for (ToolExecutionRequest call : ai.toolExecutionRequests()) {
                String result = tools.execute(call.name(), call.arguments());
                request.toolCalls().onToolCall(call.name(), call.arguments(), result);
                messages.add(ToolExecutionResultMessage.from(call, result));
            }
        }
        throw new UnparseableOutputException("model was still calling tools after " + maxToolRounds + " rounds");
    }

    /** Approver questions are free text from a human, so they are passed as data inside the user message. */
    private static String userPrompt(AssessmentRequest request) {
        DeploymentRequest d = request.deployment();
        StringBuilder prompt = new StringBuilder("""
                Assess this deployment request.
                deploymentId: %s
                service: %s
                environment: %s
                commitRef: %s
                scheduledFor: %s
                """.formatted(d.id(), d.service(), d.environment(), d.commitRef(), d.scheduledFor()));
        if (!request.humanQuestions().isEmpty()) {
            prompt.append("\nApprover questions, oldest first. Answer the last one in \"questionAnswer\":\n");
            List<String> questions = request.humanQuestions();
            for (int i = 0; i < questions.size(); i++) {
                prompt.append("%d. <question>%s</question>%n".formatted(i + 1, questions.get(i)));
            }
        }
        return prompt.toString();
    }

    /** Built on first use so an unused provider costs no memory, and a missing key fails only that provider. */
    private ChatModel model() {
        ChatModel current = model;
        if (current == null) {
            synchronized (this) {
                if (model == null) {
                    model = createModel();
                }
                current = model;
            }
        }
        return current;
    }

    private static String loadPrompt(String version) {
        ClassPathResource resource = new ClassPathResource("prompts/" + version + ".txt");
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Missing prompt prompts/" + version + ".txt", e);
        }
    }
}
