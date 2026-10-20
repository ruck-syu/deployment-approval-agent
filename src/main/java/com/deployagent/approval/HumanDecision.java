package com.deployagent.approval;

public record HumanDecision(Action action, String comment, String approver) {

    public enum Action {
        APPROVE,
        REJECT,
        REQUEST_INFO
    }
}
