package com.deployagent.context;

/**
 * @param available     false when no test run was found for the commit; "unknown" is not the same as "failing"
 * @param coverageDelta percentage-point change in line coverage, null when not reported
 */
public record TestResults(boolean available, int passed, int failed, int skipped, Double coverageDelta) {

    public static TestResults unavailable() {
        return new TestResults(false, 0, 0, 0, null);
    }

    public boolean hasFailures() {
        return available && failed > 0;
    }
}
