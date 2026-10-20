package com.deployagent.assessment;

/**
 * Produces advisory risk assessments. Implementations: rule-based (deterministic), Gemini and Ollama.
 * An assessment only ever feeds the policy engine; it cannot approve anything by itself.
 */
public interface RiskAssessor {

    /** Stable identifier stored with each assessment, e.g. "rule-based" or "gemini". */
    String name();

    RiskAssessment assess(AssessmentRequest request);
}
