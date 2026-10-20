package com.deployagent.context.github;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param enabled      swaps in {@link GitHubDiffTool}; the other context tools stay mocked
 * @param token        optional; without one GitHub allows 60 requests an hour per IP and only public repos
 * @param apiUrl       https://api.github.com, or a GitHub Enterprise Server API root
 * @param repositories {@code owner/repo} names read from GitHub. Refs to any other repository use the mock data, so
 *                     a public demo can't be used to read whatever the token can see.
 * @param timeout      connect and read timeout for each GitHub request
 */
@ConfigurationProperties("app.context.github")
public record GitHubProperties(
        @DefaultValue("false") boolean enabled,
        String token,
        @DefaultValue("https://api.github.com") String apiUrl,
        @DefaultValue List<String> repositories,
        @DefaultValue("10s") Duration timeout) {

    public GitHubProperties {
        repositories = repositories.stream().map(String::strip).filter(r -> !r.isEmpty()).toList();
        apiUrl = apiUrl.replaceAll("/+$", "");
    }

    /** GitHub owner and repository names are case-insensitive. */
    public boolean allows(String repository) {
        return repositories.stream().anyMatch(repository::equalsIgnoreCase);
    }

    public boolean hasToken() {
        return token != null && !token.isBlank();
    }

    @Override
    public String toString() {
        // Keeps the token out of logs and error messages that print the properties.
        return "GitHubProperties[enabled=%s, token=%s, apiUrl=%s, repositories=%s, timeout=%s]"
                .formatted(enabled, hasToken() ? "***" : "none", apiUrl, repositories, timeout);
    }
}
