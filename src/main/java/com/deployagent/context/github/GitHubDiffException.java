package com.deployagent.context.github;

/** The diff could not be read from GitHub. The context gatherer records the message and treats the diff as unknown. */
public class GitHubDiffException extends RuntimeException {

    public GitHubDiffException(String message) {
        super(message);
    }

    public GitHubDiffException(String message, Throwable cause) {
        super(message, cause);
    }
}
