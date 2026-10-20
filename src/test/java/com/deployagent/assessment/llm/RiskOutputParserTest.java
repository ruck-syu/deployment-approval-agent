package com.deployagent.assessment.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.deployagent.assessment.RiskLevel;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RiskOutputParserTest {

    final RiskOutputParser parser = new RiskOutputParser(new ObjectMapper());

    @Test
    void acceptsAValidReply() {
        var out = parser.parse("""
                {"riskScore": 0.72, "level": "HIGH", "reasons": ["Touches payments", "Tier-1"], "confidence": 0.8}
                """, false);

        assertThat(out.riskScore()).isEqualTo(0.72);
        assertThat(out.level()).isEqualTo(RiskLevel.HIGH);
        assertThat(out.reasons()).containsExactly("Touches payments", "Tier-1");
        assertThat(out.confidence()).isEqualTo(0.8);
        assertThat(out.questionAnswer()).isNull();
    }

    @Test
    void toleratesMarkdownFencesAndUnknownFields() {
        var out = parser.parse("""
                Here is my assessment:
                ```json
                {"riskScore": 0.1, "level": "LOW", "reasons": ["Docs only"], "confidence": 0.9, "extra": true}
                ```
                """, false);

        assertThat(out.level()).isEqualTo(RiskLevel.LOW);
    }

    @Test
    void requiresAnAnswerWhenAQuestionWasAsked() {
        String noAnswer = """
                {"riskScore": 0.1, "level": "LOW", "reasons": ["Docs only"], "confidence": 0.9}
                """;
        assertThatThrownBy(() -> parser.parse(noAnswer, true)).isInstanceOf(UnparseableOutputException.class)
                .hasMessageContaining("questionAnswer is required");

        var out = parser.parse(noAnswer.replace("}", ", \"questionAnswer\": \"  Yes, on Tuesday. \"}"), true);
        assertThat(out.questionAnswer()).isEqualTo("Yes, on Tuesday.");
    }

    @Test
    void truncatesOverlongReasons() {
        var out = parser.parse("""
                {"riskScore": 0.1, "level": "LOW", "reasons": ["%s"], "confidence": 0.9}
                """.formatted("x".repeat(1000)), false);

        assertThat(out.reasons().getFirst()).hasSize(RiskOutputParser.MAX_REASON_LENGTH).endsWith("…");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "I think it is fine.",
            "{not json}",
            "[1, 2]",
            "{\"level\": \"LOW\", \"reasons\": [\"a\"], \"confidence\": 0.9}",
            "{\"riskScore\": \"0.2\", \"level\": \"LOW\", \"reasons\": [\"a\"], \"confidence\": 0.9}",
            "{\"riskScore\": 1.2, \"level\": \"HIGH\", \"reasons\": [\"a\"], \"confidence\": 0.9}",
            "{\"riskScore\": 0.2, \"level\": \"LOW\", \"reasons\": [\"a\"], \"confidence\": -0.1}",
            "{\"riskScore\": 0.2, \"level\": \"low\", \"reasons\": [\"a\"], \"confidence\": 0.9}",
            "{\"riskScore\": 0.2, \"level\": \"CRITICAL\", \"reasons\": [\"a\"], \"confidence\": 0.9}",
            "{\"riskScore\": 0.2, \"level\": \"LOW\", \"reasons\": [], \"confidence\": 0.9}",
            "{\"riskScore\": 0.2, \"level\": \"LOW\", \"reasons\": \"a\", \"confidence\": 0.9}",
            "{\"riskScore\": 0.2, \"level\": \"LOW\", \"reasons\": [\"a\", 3], \"confidence\": 0.9}",
            "{\"riskScore\": 0.2, \"level\": \"LOW\", \"reasons\": [\"  \"], \"confidence\": 0.9}",
            "{\"riskScore\": 0.2, \"level\": \"LOW\", \"reasons\": [\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\",\"8\",\"9\"], "
                    + "\"confidence\": 0.9}",
    })
    void rejectsRepliesThatDoNotMatchTheSchema(String reply) {
        assertThatThrownBy(() -> parser.parse(reply, false)).isInstanceOf(UnparseableOutputException.class);
    }
}
