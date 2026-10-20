package com.deployagent.context.mock;

import com.deployagent.context.FileChange;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.PolicyOutcome;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Synthetic fixture data behind the mock context tools, loaded from {@code classpath:demo/scenarios.json}.
 * Evals add their own fixtures at runtime through {@link #registerCommit} and {@link #registerService}.
 */
@Component
public class MockContextStore {

    static final String FIXTURES = "demo/scenarios.json";

    public record TestFixture(Boolean available, int passed, int failed, int skipped, Double coverageDelta) {
    }

    /**
     * @param files null means the diff could not be fetched
     * @param tests null means CI never reported for this commit
     */
    public record CommitFixture(List<FileChange> files, TestFixture tests) {
    }

    public record IncidentFixture(String id, String severity, String title, int daysAgo) {
    }

    public record ServiceFixture(String name, int tier, List<IncidentFixture> incidents) {

        public ServiceFixture {
            incidents = incidents == null ? List.of() : List.copyOf(incidents);
        }
    }

    public enum Schedule { NOW, NEXT_FRIDAY_EVENING }

    public record DemoScenario(String key, String title, String service, Environment environment, String commitRef,
            Schedule schedule, PolicyOutcome expectedOutcome, String story) {
    }

    private record Fixtures(List<ServiceFixture> services, Map<String, CommitFixture> commits,
            List<DemoScenario> scenarios) {
    }

    private final Map<String, ServiceFixture> services = new ConcurrentHashMap<>();
    private final Map<String, CommitFixture> commits = new ConcurrentHashMap<>();
    private final List<DemoScenario> scenarios;

    public MockContextStore(ObjectMapper objectMapper) {
        Fixtures fixtures;
        try (InputStream in = new ClassPathResource(FIXTURES).getInputStream()) {
            fixtures = objectMapper.readerFor(Fixtures.class)
                    .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(in);
        } catch (IOException e) {
            throw new IllegalStateException("Could not load " + FIXTURES, e);
        }
        fixtures.services().forEach(this::registerService);
        commits.putAll(fixtures.commits());
        scenarios = List.copyOf(fixtures.scenarios());
    }

    public List<DemoScenario> scenarios() {
        return scenarios;
    }

    public Optional<ServiceFixture> service(String name) {
        return Optional.ofNullable(services.get(name));
    }

    /** Fixture for the commit, or generated data for commits the fixtures don't know. */
    public CommitFixture commit(String commitRef) {
        CommitFixture fixture = commits.get(commitRef);
        return fixture != null ? fixture : generated(commitRef);
    }

    public void registerService(ServiceFixture service) {
        services.put(service.name(), service);
    }

    public void registerCommit(String commitRef, CommitFixture commit) {
        commits.put(commitRef, commit);
    }

    /**
     * Any commit ref typed into the API gets a small, green, non-sensitive change, so ad-hoc requests behave
     * like an ordinary deploy. Seeded from the ref so a re-assessment sees exactly the same facts.
     */
    private static CommitFixture generated(String commitRef) {
        Random random = new Random(commitRef.hashCode());
        int fileCount = 1 + random.nextInt(4);
        List<FileChange> files = new ArrayList<>();
        for (int i = 1; i <= fileCount; i++) {
            files.add(new FileChange("src/main/java/com/acme/app/Feature" + i + ".java",
                    5 + random.nextInt(36), random.nextInt(16)));
        }
        double coverageDelta = Math.round((random.nextDouble() - 0.5) * 10) / 10.0;
        TestFixture tests = new TestFixture(true, 50 + random.nextInt(200), 0, random.nextInt(3), coverageDelta);
        return new CommitFixture(List.copyOf(files), tests);
    }
}
