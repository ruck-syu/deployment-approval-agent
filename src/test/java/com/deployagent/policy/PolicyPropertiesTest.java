package com.deployagent.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.convert.ApplicationConversionService;

/** Binds the record the way Spring Boot does, so a typo-free YAML override is known to work. */
class PolicyPropertiesTest {

    private static PolicyProperties bind(Map<String, String> props) {
        Binder binder = new Binder(List.of(new MapConfigurationPropertySource(props)), null,
                ApplicationConversionService.getSharedInstance());
        return binder.bindOrCreate("app.policy", PolicyProperties.class);
    }

    @Test
    void defaultsMatchTheSpec() {
        PolicyProperties p = bind(Map.of());
        assertThat(p.riskThreshold()).isEqualTo(0.5);
        assertThat(p.confidenceThreshold()).isEqualTo(0.6);
        assertThat(p.timezone().getId()).isEqualTo("Asia/Kolkata");
        assertThat(p.freezeWindows()).containsExactly(
                new PolicyProperties.FreezeWindow(DayOfWeek.FRIDAY, LocalTime.of(16, 0), null));
        assertThat(p.disabledRules()).isEmpty();
    }

    @Test
    void overridesBindFromFlatProperties() {
        PolicyProperties p = bind(Map.of(
                "app.policy.risk-threshold", "0.4",
                "app.policy.disabled-rules", "freeze-window,low-confidence",
                "app.policy.freeze-windows[0].day", "SATURDAY",
                "app.policy.freeze-windows[0].start", "09:30",
                "app.policy.freeze-windows[0].end", "12:00"));
        assertThat(p.riskThreshold()).isEqualTo(0.4);
        assertThat(p.disabledRules()).containsExactlyInAnyOrder("freeze-window", "low-confidence");
        assertThat(p.freezeWindows()).containsExactly(
                new PolicyProperties.FreezeWindow(DayOfWeek.SATURDAY, LocalTime.of(9, 30), LocalTime.of(12, 0)));
    }

    @Test
    void emptyDisabledRulesEnvVarMeansNone() {
        assertThat(bind(Map.of("app.policy.disabled-rules", "")).disabledRules()).isEmpty();
    }
}
