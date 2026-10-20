package com.deployagent.assessment;

public enum FallbackReason {
    TIMEOUT,
    RATE_LIMITED,
    UNPARSEABLE_OUTPUT,
    DAILY_CAP_REACHED,
    NOT_CONFIGURED,
    PROVIDER_ERROR
}
