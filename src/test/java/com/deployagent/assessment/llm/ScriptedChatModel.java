package com.deployagent.assessment.llm;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** A ChatModel that plays back scripted replies and records every request it receives. */
public class ScriptedChatModel implements ChatModel {

    public static final String MODEL = "fake-model-001";

    private final Queue<Function<ChatRequest, ChatResponse>> script = new ConcurrentLinkedQueue<>();
    public final List<ChatRequest> requests = new CopyOnWriteArrayList<>();

    public static String validJson(double riskScore, String level, double confidence) {
        return """
                {"riskScore": %s, "level": "%s", "reasons": ["Scripted reason"], "confidence": %s}
                """.formatted(riskScore, level, confidence);
    }

    public ScriptedChatModel reply(String text) {
        return then(request -> response(AiMessage.from(text)));
    }

    public ScriptedChatModel toolCalls(ToolExecutionRequest... calls) {
        return then(request -> response(AiMessage.from(calls)));
    }

    public ScriptedChatModel fail(RuntimeException error) {
        return then(request -> {
            throw error;
        });
    }

    public ScriptedChatModel then(Function<ChatRequest, ChatResponse> step) {
        script.add(step);
        return this;
    }

    public static ToolExecutionRequest call(String id, String tool, String argumentsJson) {
        return ToolExecutionRequest.builder().id(id).name(tool).arguments(argumentsJson).build();
    }

    public static ChatResponse response(AiMessage message) {
        return ChatResponse.builder().aiMessage(message).tokenUsage(new TokenUsage(100, 20)).modelName(MODEL).build();
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        requests.add(request);
        Function<ChatRequest, ChatResponse> step = script.poll();
        if (step == null) {
            throw new IllegalStateException("Script exhausted after " + requests.size() + " requests");
        }
        return step.apply(request);
    }
}
