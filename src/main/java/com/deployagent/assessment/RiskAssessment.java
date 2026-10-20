package com.deployagent.assessment;

import java.util.List;

/**
 * Validated assessor output plus provenance metadata.
 *
 * @param questionAnswer answer to the approver's latest question, when one was asked
 */
public record RiskAssessment(
        double riskScore,
        RiskLevel level,
        List<String> reasons,
        double confidence,
        String questionAnswer,
        AssessmentMetadata metadata) {

    public RiskAssessment {
        if (riskScore < 0 || riskScore > 1) {
            throw new IllegalArgumentException("riskScore must be within [0,1]: " + riskScore);
        }
        if (confidence < 0 || confidence > 1) {
            throw new IllegalArgumentException("confidence must be within [0,1]: " + confidence);
        }
        reasons = List.copyOf(reasons);
    }

    public RiskAssessment withMetadata(AssessmentMetadata newMetadata) {
        return new RiskAssessment(riskScore, level, reasons, confidence, questionAnswer, newMetadata);
    }
}
