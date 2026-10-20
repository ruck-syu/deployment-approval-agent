package com.deployagent.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.context.mock.MockContextStore.ServiceFixture;
import com.deployagent.eval.EvalScenarios.Scenario;
import com.deployagent.policy.PolicyOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Runs in the normal build, so a broken scenario file is caught even when the eval itself is not run. */
class EvalScenariosTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final EvalScenarios eval = load();

    private static EvalScenarios load() {
        try {
            return EvalScenarios.load(new ObjectMapper().registerModule(new JavaTimeModule()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void hasFortyScenariosCoveringEveryOutcome() {
        assertThat(eval.scenarios()).hasSize(40);
        assertThat(eval.scenarios()).extracting(Scenario::expected).contains(PolicyOutcome.values());
    }

    @Test
    void everyServiceIsInTheCatalogExceptTheDeliberatelyUnknownOne() {
        Set<String> catalog = eval.services().stream().map(ServiceFixture::name).collect(Collectors.toSet());
        Set<String> unknown = eval.scenarios().stream().map(Scenario::service)
                .filter(s -> !catalog.contains(s)).collect(Collectors.toSet());
        // Anything else here is a typo, which would silently turn a scenario into an "unknown service" case.
        assertThat(unknown).containsExactly("legacy-batch-runner");
    }

    @Test
    void schedulesResolveToTheNextOccurrenceInThePolicyTimezone() {
        // A Friday at 17:00 IST: "next Friday" must be a week out, never the current moment.
        Clock clock = Clock.fixed(ZonedDateTime.of(2026, 10, 16, 17, 0, 0, 0, IST).toInstant(), ZoneOffset.UTC);
        Instant next = new EvalScenarios.Schedule(DayOfWeek.FRIDAY, LocalTime.of(17, 30)).next(clock, IST);
        assertThat(next).isEqualTo(ZonedDateTime.of(2026, 10, 23, 17, 30, 0, 0, IST).toInstant());

        Scenario withoutSchedule = eval.scenarios().stream().filter(s -> s.id().equals("docs-only-prod"))
                .findFirst().orElseThrow();
        assertThat(withoutSchedule.schedule()).isEqualTo(EvalScenarios.Schedule.DEFAULT);
    }

    @Test
    void outageScenariosKeepTheirMissingEvidence() {
        Scenario noDiff = eval.scenarios().stream().filter(s -> s.id().equals("diff-unavailable-prod"))
                .findFirst().orElseThrow();
        Scenario noCi = eval.scenarios().stream().filter(s -> s.id().equals("no-ci-results-prod"))
                .findFirst().orElseThrow();
        assertThat(noDiff.commit().files()).isNull();
        assertThat(noCi.commit().tests()).isNull();
    }
}
