package com.deployagent.approval;

public enum ApprovalTaskStatus {
    PENDING,
    APPROVED,
    REJECTED,
    /** The approver asked a question; the agent re-assesses and a fresh task is opened. */
    INFO_REQUESTED,
    /** Timed out and handed to the next approver in the chain. */
    ESCALATED
}
