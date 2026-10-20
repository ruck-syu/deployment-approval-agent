package com.deployagent.assessment.llm;

/** The model's reply could not be turned into a valid assessment. */
public class UnparseableOutputException extends RuntimeException {

    public UnparseableOutputException(String message) {
        super(message);
    }
}
