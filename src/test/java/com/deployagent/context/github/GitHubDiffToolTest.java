package com.deployagent.context.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.deployagent.context.DiffSummary;
import com.deployagent.context.SensitiveArea;
import com.deployagent.context.SensitivePath;
import com.deployagent.context.mock.MockContextStore;
import com.deployagent.context.mock.MockDiffTool;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.DeploymentStatus;
import com.deployagent.deployment.Environment;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GitHubDiffToolTest {

    static final String API = "https://api.github.com";
    static final Instant NOW = Instant.parse("2026-03-10T06:00:00Z");

    final MockDiffTool mock = new MockDiffTool(new MockContextStore(new ObjectMapper()));
    final RestClient.Builder builder = RestClient.builder();
    final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    GitHubDiffTool tool(String token) {
        return new GitHubDiffTool(new GitHubProperties(true, token, API, List.of("acme/shop"), Duration.ofSeconds(5)),
                builder.build(), mock);
    }

    static DeploymentRequest deployment(String commitRef) {
        return new DeploymentRequest(UUID.randomUUID(), "shop-api", Environment.PRODUCTION, commitRef, "test", NOW,
                DeploymentStatus.GATHERING_CONTEXT, "trace", null, 0, NOW, NOW);
    }

    static HttpHeaders link(String next) {
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.LINK, "<%s>; rel=\"next\", <%s>; rel=\"last\"".formatted(next, next));
        return headers;
    }

    static String files(String... entries) {
        return "[" + String.join(",", entries) + "]";
    }

    static String file(String name, int additions, int deletions) {
        return "{\"filename\":\"%s\",\"additions\":%d,\"deletions\":%d,\"status\":\"modified\"}"
                .formatted(name, additions, deletions);
    }

    @AfterEach
    void allExpectedRequestsWereMade() {
        server.verify();
    }

    @Test
    void readsAPullRequestAcrossPagesWithTheToken() {
        server.expect(requestTo(API + "/repos/acme/shop/pulls/42"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer t0ken"))
                .andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
                .andRespond(withSuccess("{\"changed_files\":3,\"head\":{\"sha\":\"0123456789abcdef0123\"}}",
                        MediaType.APPLICATION_JSON));
        String page2 = API + "/repositories/7/pulls/42/files?per_page=100&page=2";
        server.expect(requestTo(API + "/repos/acme/shop/pulls/42/files?per_page=100"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer t0ken"))
                .andRespond(withSuccess(files(file("src/payments/Refund.java", 10, 2), file("README.md", 1, 0)),
                        MediaType.APPLICATION_JSON).headers(link(page2)));
        server.expect(requestTo(page2))
                .andRespond(withSuccess(files("{\"filename\":\"src/core/Ledger.java\","
                        + "\"previous_filename\":\"src/billing/Ledger.java\",\"status\":\"renamed\","
                        + "\"additions\":0,\"deletions\":0}"), MediaType.APPLICATION_JSON));

        DiffSummary diff = tool("t0ken").getDiff(deployment("acme/shop#42"));

        assertThat(diff.available()).isTrue();
        assertThat(diff.filesChanged()).isEqualTo(3);
        assertThat(diff.linesAdded()).isEqualTo(11);
        assertThat(diff.linesRemoved()).isEqualTo(2);
        assertThat(diff.files()).containsExactly("src/payments/Refund.java", "README.md",
                "src/billing/Ledger.java -> src/core/Ledger.java");
        // The renamed file left billing/, which still counts as a payments change.
        assertThat(diff.sensitivePaths()).containsExactly(
                new SensitivePath(SensitiveArea.PAYMENTS, "src/payments/Refund.java"),
                new SensitivePath(SensitiveArea.PAYMENTS, "src/billing/Ledger.java -> src/core/Ledger.java"));
        assertThat(diff.source()).isEqualTo("github:acme/shop@0123456789ab");
    }

    @Test
    void readsACommitByBranchNameWithoutATokenWhenNoneIsSet() {
        server.expect(requestTo(API + "/repos/acme/shop/commits/feature/pay-v2?per_page=100"))
                .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                .andRespond(withSuccess("{\"sha\":\"abc123\",\"files\":"
                        + files(file("src/main/resources/db/migration/V9__orders.sql", 20, 0)) + "}",
                        MediaType.APPLICATION_JSON));

        DiffSummary diff = tool(null).getDiff(deployment("acme/shop@feature/pay-v2"));

        assertThat(diff.touches(SensitiveArea.MIGRATIONS)).isTrue();
        assertThat(diff.totalLinesChanged()).isEqualTo(20);
        assertThat(diff.source()).isEqualTo("github:acme/shop@abc123");
    }

    @Test
    void refsOutsideTheAllowedRepositoriesUseTheMockData() {
        GitHubDiffTool tool = tool("t0ken");

        for (String ref : List.of("demo/payments-api#202", "someone/else#1", "other/repo@main", "plain-ref")) {
            DeploymentRequest deployment = deployment(ref);
            assertThat(tool.getDiff(deployment)).as(ref).isEqualTo(mock.getDiff(deployment));
        }
        // verify(): not a single request reached GitHub.
    }

    @Test
    void allowedRepositoriesMatchCaseInsensitively() {
        server.expect(requestTo(API + "/repos/Acme/Shop/commits/abc?per_page=100"))
                .andRespond(withSuccess("{\"sha\":\"abc\",\"files\":[]}", MediaType.APPLICATION_JSON));

        assertThat(tool("t0ken").getDiff(deployment("Acme/Shop@abc")).source()).startsWith("github:");
    }

    @Test
    void notFoundIsReportedAsAFailure() {
        server.expect(requestTo(API + "/repos/acme/shop/pulls/9")).andRespond(withResourceNotFound());

        assertThatThrownBy(() -> tool("t0ken").getDiff(deployment("acme/shop#9")))
                .isInstanceOf(GitHubDiffException.class)
                .hasMessageContaining("acme/shop#9 was not found on GitHub");
    }

    @Test
    void rateLimitIsReportedWithTheRemainingQuota() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-RateLimit-Remaining", "0");
        server.expect(requestTo(API + "/repos/acme/shop/pulls/9"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).headers(headers));

        assertThatThrownBy(() -> tool(null).getDiff(deployment("acme/shop#9")))
                .isInstanceOf(GitHubDiffException.class)
                .hasMessageContaining("X-RateLimit-Remaining=0");
    }

    @Test
    void unreachableGitHubIsReportedAsAFailure() {
        server.expect(requestTo(API + "/repos/acme/shop/pulls/9"))
                .andRespond(withException(new IOException("connect timed out")));

        assertThatThrownBy(() -> tool("t0ken").getDiff(deployment("acme/shop#9")))
                .isInstanceOf(GitHubDiffException.class)
                .hasMessageContaining("could not be reached");
    }

    @Test
    void aPullRequestOverTheFileLimitIsNotReadPartially() {
        server.expect(requestTo(API + "/repos/acme/shop/pulls/5"))
                .andRespond(withSuccess("{\"changed_files\":1500,\"head\":{\"sha\":\"abc\"}}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> tool("t0ken").getDiff(deployment("acme/shop#5")))
                .isInstanceOf(GitHubDiffException.class)
                .hasMessageContaining("too large");
    }

    @Test
    void aCommitOverTheFileLimitIsNotReadPartially() {
        String many = IntStream.range(0, GitHubDiffTool.MAX_FILES + 1)
                .mapToObj(i -> file("src/F" + i + ".java", 1, 0))
                .collect(Collectors.joining(",", "[", "]"));
        server.expect(requestTo(API + "/repos/acme/shop/commits/abc?per_page=100"))
                .andRespond(withSuccess("{\"sha\":\"abc\",\"files\":" + many + "}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> tool("t0ken").getDiff(deployment("acme/shop@abc")))
                .isInstanceOf(GitHubDiffException.class)
                .hasMessageContaining("too large");
    }

    @Test
    void anIncompleteFileListingIsAFailure() {
        server.expect(requestTo(API + "/repos/acme/shop/pulls/6"))
                .andRespond(withSuccess("{\"changed_files\":3,\"head\":{\"sha\":\"abc\"}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(API + "/repos/acme/shop/pulls/6/files?per_page=100"))
                .andRespond(withSuccess(files(file("README.md", 1, 0)), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> tool("t0ken").getDiff(deployment("acme/shop#6")))
                .isInstanceOf(GitHubDiffException.class)
                .hasMessageContaining("listed 1 of the 3");
    }

    @Test
    void refsThatCouldEscapeTheCommitsPathAreRejectedBeforeAnyRequest() {
        GitHubDiffTool tool = tool("t0ken");

        for (String ref : List.of("acme/shop@../../user", "acme/shop@main..dev", "acme/shop@/etc", "acme/shop@a//b")) {
            assertThatThrownBy(() -> tool.getDiff(deployment(ref))).as(ref)
                    .isInstanceOf(GitHubDiffException.class)
                    .hasMessageContaining("Not a commit SHA, branch or tag");
        }
    }

    @Test
    void paginationLinksToAnotherHostAreNotFollowed() {
        server.expect(requestTo(API + "/repos/acme/shop/commits/abc?per_page=100"))
                .andRespond(withSuccess("{\"sha\":\"abc\",\"files\":" + files(file("a.txt", 1, 0)) + "}",
                        MediaType.APPLICATION_JSON).headers(link("https://evil.example/steal?page=2")));

        assertThatThrownBy(() -> tool("t0ken").getDiff(deployment("acme/shop@abc")))
                .isInstanceOf(GitHubDiffException.class)
                .hasMessageContaining("Refusing to follow");
    }

    @Test
    void propertiesNormaliseInputAndNeverPrintTheToken() {
        GitHubProperties properties = new GitHubProperties(true, "ghp_secret", "https://ghe.example/api/v3/",
                List.of(" acme/shop ", ""), Duration.ofSeconds(5));

        assertThat(properties.apiUrl()).isEqualTo("https://ghe.example/api/v3");
        assertThat(properties.repositories()).containsExactly("acme/shop");
        assertThat(properties.allows("ACME/shop")).isTrue();
        assertThat(properties.allows("acme/shop2")).isFalse();
        assertThat(properties.toString()).doesNotContain("ghp_secret").contains("token=***");
    }
}
