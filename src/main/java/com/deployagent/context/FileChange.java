package com.deployagent.context;

/** One file in a diff, as reported by the mock fixtures or the GitHub compare API. */
public record FileChange(String path, int added, int removed) {
}
