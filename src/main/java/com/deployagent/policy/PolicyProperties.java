package com.deployagent.policy;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param riskThreshold       a risk score strictly above this requires a human
 * @param confidenceThreshold an assessment confidence strictly below this requires a human
 * @param timezone            zone in which freeze windows are expressed
 * @param freezeWindows       deploy windows that require a human; defaults to Friday from 16:00 to midnight
 * @param disabledRules       rule ids to switch off, e.g. for a sandbox environment
 */
@ConfigurationProperties("app.policy")
public record PolicyProperties(
        @DefaultValue("0.5") double riskThreshold,
        @DefaultValue("0.6") double confidenceThreshold,
        @DefaultValue("Asia/Kolkata") ZoneId timezone,
        List<FreezeWindow> freezeWindows,
        @DefaultValue Set<String> disabledRules) {

    public PolicyProperties {
        if (freezeWindows == null) {
            freezeWindows = List.of(new FreezeWindow(DayOfWeek.FRIDAY, LocalTime.of(16, 0), null));
        }
        if (riskThreshold < 0 || riskThreshold > 1 || confidenceThreshold < 0 || confidenceThreshold > 1) {
            throw new IllegalArgumentException("Policy thresholds must be within [0,1]");
        }
    }

    public static PolicyProperties defaults() {
        return new PolicyProperties(0.5, 0.6, ZoneId.of("Asia/Kolkata"), null, Set.of());
    }

    /** @param end exclusive; null means until midnight */
    public record FreezeWindow(DayOfWeek day, LocalTime start, LocalTime end) {

        public boolean contains(DayOfWeek d, LocalTime t) {
            return d == day && !t.isBefore(start) && (end == null || t.isBefore(end));
        }

        @Override
        public String toString() {
            return day + " " + start + "-" + (end == null ? "24:00" : end);
        }
    }
}
