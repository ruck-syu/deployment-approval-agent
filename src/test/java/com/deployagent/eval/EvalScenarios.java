package com.deployagent.eval;

import com.deployagent.context.FileChange;
import com.deployagent.context.mock.MockContextStore.CommitFixture;
import com.deployagent.context.mock.MockContextStore.ServiceFixture;
import com.deployagent.context.mock.MockContextStore.TestFixture;
import com.deployagent.deployment.Environment;
import com.deployagent.policy.PolicyOutcome;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The eval set in {@code evals/scenarios.json}: a service catalog plus one deployment per scenario. */
public record EvalScenarios(List<ServiceFixture> services, List<Scenario> scenarios) {

    /** Relative to the project root, which is the working directory for Maven test runs. */
    public static final Path FILE = Path.of("evals", "scenarios.json");

    /** A day and time in the policy timezone; the deployment is scheduled for its next occurrence. */
    public record Schedule(DayOfWeek day, LocalTime time) {

        /** Tuesday late morning: outside every default freeze window. */
        static final Schedule DEFAULT = new Schedule(DayOfWeek.TUESDAY, LocalTime.of(11, 0));

        Instant next(Clock clock, ZoneId zone) {
            return ZonedDateTime.now(clock.withZone(zone)).with(TemporalAdjusters.next(day)).with(time).toInstant();
        }
    }

    /**
     * @param files null means the diff could not be fetched
     * @param tests null means CI never reported
     */
    public record Scenario(String id, String category, PolicyOutcome expected, String service,
            Environment environment, Schedule schedule, List<FileChange> files, TestFixture tests, String why) {

        public Scenario {
            schedule = schedule == null ? Schedule.DEFAULT : schedule;
        }

        public String commitRef() {
            return "eval/" + id;
        }

        public CommitFixture commit() {
            return new CommitFixture(files, tests);
        }
    }

    public static EvalScenarios load(ObjectMapper objectMapper) throws IOException {
        EvalScenarios eval = objectMapper.readerFor(EvalScenarios.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .readValue(FILE.toFile());
        eval.validate();
        return eval;
    }

    /** Fails fast on a malformed file, so a typo can't quietly turn into a scenario that tests nothing. */
    private void validate() {
        if (services == null || scenarios == null || scenarios.isEmpty()) {
            throw new IllegalArgumentException(FILE + " needs 'services' and a non-empty 'scenarios' list");
        }
        Set<String> ids = new HashSet<>();
        for (Scenario s : scenarios) {
            if (s.id() == null || !s.id().matches("[a-z0-9-]+") || !ids.add(s.id())) {
                throw new IllegalArgumentException("Scenario ids must be unique kebab-case: " + s.id());
            }
            if (s.expected() == null || s.service() == null || s.environment() == null || s.category() == null
                    || s.why() == null || s.why().isBlank()) {
                throw new IllegalArgumentException("Scenario " + s.id()
                        + " needs expected, service, environment, category and why");
            }
        }
    }
}
