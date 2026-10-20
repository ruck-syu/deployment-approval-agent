package com.deployagent.assessment;

/**
 * @param requestedAssessor the configured assessor
 * @param assessor          the assessor that actually produced the result (differs when a fallback happened)
 * @param fallbackReason    why the requested assessor was not used, null when it was
 */
public record AssessmentMetadata(
        String requestedAssessor,
        String assessor,
        String modelName,
        String promptVersion,
        int inputTokens,
        int outputTokens,
        int llmCalls,
        boolean fallbackUsed,
        FallbackReason fallbackReason,
        long latencyMs) {

    public static AssessmentMetadata deterministic(String assessor, long latencyMs) {
        return new AssessmentMetadata(assessor, assessor, null, null, 0, 0, 0, false, null, latencyMs);
    }
}
