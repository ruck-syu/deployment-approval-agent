package com.deployagent.assessment.llm;

import dev.langchain4j.model.output.TokenUsage;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What one LLM assessment attempt consumed and produced. The caller owns it and reads it even when the attempt
 * fails or times out, so failed calls still count against the daily cap and every reply is audited.
 * Written by the worker thread and read by the caller, hence the concurrent types.
 */
public final class LlmRun {

    /** @param rejection why the reply was not accepted, null when it was */
    public record Reply(int attempt, String text, String rejection) {
    }

    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger inputTokens = new AtomicInteger();
    private final AtomicInteger outputTokens = new AtomicInteger();
    private final List<Reply> replies = new CopyOnWriteArrayList<>();
    private volatile String modelName;

    void callStarted() {
        calls.incrementAndGet();
    }

    void recordUsage(TokenUsage usage, String reportedModel) {
        if (usage != null) {
            inputTokens.addAndGet(usage.inputTokenCount() == null ? 0 : usage.inputTokenCount());
            outputTokens.addAndGet(usage.outputTokenCount() == null ? 0 : usage.outputTokenCount());
        }
        if (reportedModel != null) {
            modelName = reportedModel;
        }
    }

    void recordReply(int attempt, String text, String rejection) {
        replies.add(new Reply(attempt, text, rejection));
    }

    public int calls() {
        return calls.get();
    }

    public int inputTokens() {
        return inputTokens.get();
    }

    public int outputTokens() {
        return outputTokens.get();
    }

    public List<Reply> replies() {
        return List.copyOf(replies);
    }

    /** The model version the provider reported, which can be more specific than the configured name. */
    public String modelName() {
        return modelName;
    }
}
