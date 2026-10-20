package com.deployagent.job;

public enum JobType {
    /** Move a deployment forward from whatever automated state it is in. Idempotent per state. */
    ADVANCE,
    /** Fires when an approval task's deadline passes; escalates if the task is still pending. */
    APPROVAL_TIMEOUT
}
