package com.deployagent.context.github;

import com.deployagent.context.DiffSummary;
import com.deployagent.context.DiffTool;
import com.deployagent.context.FileChange;
import com.deployagent.context.mock.MockDiffTool;
import com.deployagent.deployment.DeploymentRequest;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code getDiff} backed by the GitHub REST API, for refs to an allowed repository:
 * <ul>
 *   <li>{@code owner/repo#123}: pull request 123</li>
 *   <li>{@code owner/repo@<sha|branch|tag>}: a single commit (for a merge commit, against its first parent)</li>
 * </ul>
 * Every other ref, including the demo fixtures, goes to the mock, so the demo keeps working with this enabled.
 * Failures throw: the context gatherer audits the message and the diff counts as unknown, which needs a human.
 */
@Component
@Primary
@ConditionalOnProperty(name = "app.context.github.enabled", havingValue = "true")
public class GitHubDiffTool implements DiffTool {

    public static final String SOURCE = "github";
    /**
     * Larger diffs are reported as unavailable rather than partially read: a sensitive file on an unread page
     * could otherwise go unnoticed. A change this big needs a human regardless.
     */
    static final int MAX_FILES = 1000;
    static final int PAGE_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(GitHubDiffTool.class);
    private static final Pattern REF = Pattern.compile("([A-Za-z0-9-]+/[A-Za-z0-9_.-]+)(?:#(\\d{1,9})|@(.+))");
    // Path segments of a SHA, branch or tag. ".." is rejected separately: it must not climb out of /commits/.
    private static final Pattern GIT_REF = Pattern.compile("[A-Za-z0-9_.-]+(/[A-Za-z0-9_.-]+)*");
    private static final Pattern NEXT_LINK = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"");

    private final GitHubProperties properties;
    private final RestClient http;
    private final MockDiffTool mock;

    @Autowired
    public GitHubDiffTool(GitHubProperties properties, RestClient.Builder builder, MockDiffTool mock) {
        this(properties, builder.requestFactory(requestFactory(properties.timeout())).build(), mock);
    }

    GitHubDiffTool(GitHubProperties properties, RestClient http, MockDiffTool mock) {
        this.properties = properties;
        this.http = http;
        this.mock = mock;
        if (properties.repositories().isEmpty()) {
            log.warn("GitHub getDiff is enabled but GITHUB_REPOSITORIES is empty, so every diff still uses mock data");
        } else {
            log.info("getDiff reads {} from {} ({})", properties.repositories(), properties.apiUrl(),
                    properties.hasToken() ? "with a token" : "without a token: public repos, 60 requests/hour");
        }
    }

    private static JdkClientHttpRequestFactory requestFactory(Duration timeout) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NORMAL) // GitHub answers 301 for renamed repositories
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(timeout);
        return factory;
    }

    @Override
    public DiffSummary getDiff(DeploymentRequest deployment) {
        Matcher ref = REF.matcher(deployment.commitRef());
        if (!ref.matches() || !properties.allows(ref.group(1))) {
            return mock.getDiff(deployment);
        }
        String repository = ref.group(1);
        try {
            return ref.group(2) != null
                    ? pullRequest(repository, Integer.parseInt(ref.group(2)))
                    : commit(repository, ref.group(3));
        } catch (RestClientResponseException e) {
            throw new GitHubDiffException(describe(e, deployment.commitRef()), e);
        } catch (ResourceAccessException e) {
            throw new GitHubDiffException("GitHub could not be reached: " + e.getMessage(), e);
        }
    }

    private DiffSummary pullRequest(String repository, int number) {
        String path = "/repos/%s/pulls/%d".formatted(repository, number);
        JsonNode pull = get(uri(path)).getBody();
        int changedFiles = pull.path("changed_files").asInt();
        if (changedFiles > MAX_FILES) {
            throw tooLarge(changedFiles + " files");
        }
        List<FileChange> files = listFiles(uri(path + "/files?per_page=" + PAGE_SIZE), Function.identity()).files();
        if (files.size() < changedFiles) {
            throw new GitHubDiffException("GitHub listed %d of the %d changed files".formatted(files.size(),
                    changedFiles));
        }
        return DiffSummary.fromChanges(files, source(repository, pull.path("head").path("sha").asText()));
    }

    private DiffSummary commit(String repository, String gitRef) {
        if (!GIT_REF.matcher(gitRef).matches() || gitRef.contains("..")) {
            throw new GitHubDiffException("Not a commit SHA, branch or tag: " + gitRef);
        }
        Listing listing = listFiles(uri("/repos/%s/commits/%s?per_page=%d".formatted(repository, gitRef, PAGE_SIZE)),
                body -> body.path("files"));
        return DiffSummary.fromChanges(listing.files(), source(repository, listing.first().path("sha").asText()));
    }

    private record Listing(JsonNode first, List<FileChange> files) {
    }

    /** Follows GitHub's {@code Link: rel="next"} pagination until every file is read. */
    private Listing listFiles(URI first, Function<JsonNode, JsonNode> filesOf) {
        List<FileChange> files = new ArrayList<>();
        JsonNode firstBody = null;
        URI next = first;
        while (next != null) {
            ResponseEntity<JsonNode> page = get(next);
            JsonNode body = page.getBody();
            if (firstBody == null) {
                firstBody = body;
            }
            for (JsonNode file : filesOf.apply(body)) {
                files.add(fileChange(file));
            }
            if (files.size() > MAX_FILES) {
                throw tooLarge("more than " + MAX_FILES + " files");
            }
            next = nextPage(page.getHeaders());
        }
        return new Listing(firstBody, files);
    }

    private static FileChange fileChange(JsonNode file) {
        String path = file.path("filename").asText();
        // A rename keeps both paths, so moving a file out of payments/ still counts as touching payments.
        String previous = file.path("previous_filename").asText("");
        if (!previous.isEmpty()) {
            path = previous + " -> " + path;
        }
        return new FileChange(path, file.path("additions").asInt(), file.path("deletions").asInt());
    }

    private ResponseEntity<JsonNode> get(URI uri) {
        return http.get().uri(uri).headers(this::headers).retrieve().toEntity(JsonNode.class);
    }

    private void headers(HttpHeaders headers) {
        headers.set(HttpHeaders.ACCEPT, "application/vnd.github+json");
        headers.set("X-GitHub-Api-Version", "2022-11-28");
        headers.set(HttpHeaders.USER_AGENT, "deployment-approval-agent");
        if (properties.hasToken()) {
            headers.setBearerAuth(properties.token().strip());
        }
    }

    private URI uri(String pathAndQuery) {
        return URI.create(properties.apiUrl() + pathAndQuery);
    }

    private URI nextPage(HttpHeaders headers) {
        String link = headers.getFirst(HttpHeaders.LINK);
        Matcher next = link == null ? null : NEXT_LINK.matcher(link);
        if (next == null || !next.find()) {
            return null;
        }
        // The token is sent with every request, so only follow links back to the configured API.
        if (!next.group(1).startsWith(properties.apiUrl() + "/")) {
            throw new GitHubDiffException("Refusing to follow a pagination link outside " + properties.apiUrl());
        }
        return URI.create(next.group(1));
    }

    private static String source(String repository, String sha) {
        return SOURCE + ":" + repository + "@" + (sha.length() > 12 ? sha.substring(0, 12) : sha);
    }

    private static GitHubDiffException tooLarge(String size) {
        return new GitHubDiffException("Diff too large to review automatically (%s; the limit is %d)"
                .formatted(size, MAX_FILES));
    }

    private static String describe(RestClientResponseException e, String commitRef) {
        int status = e.getStatusCode().value();
        return switch (status) {
            case 401 -> "GitHub rejected the token (401)";
            case 404, 422 -> "%s was not found on GitHub, or the token can't read it (%d)".formatted(commitRef, status);
            case 403, 429 -> {
                HttpHeaders headers = e.getResponseHeaders();
                String remaining = headers == null ? null : headers.getFirst("X-RateLimit-Remaining");
                yield "GitHub refused the request: rate limit or missing permission (%d, X-RateLimit-Remaining=%s)"
                        .formatted(status, remaining == null ? "unknown" : remaining);
            }
            default -> "GitHub returned " + status + " for " + commitRef;
        };
    }
}
