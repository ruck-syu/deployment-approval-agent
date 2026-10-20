package com.deployagent.context;

import java.util.Locale;
import java.util.Optional;

public enum SensitiveArea {
    PAYMENTS("payment", "billing", "checkout"),
    AUTH("auth", "login", "security", "session", "oauth"),
    MIGRATIONS("migration", "db/changelog", "flyway", "schema");

    private final String[] markers;

    SensitiveArea(String... markers) {
        this.markers = markers;
    }

    /** Path-based classification shared by the mock and GitHub diff providers. */
    public static Optional<SensitiveArea> classify(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        for (SensitiveArea area : values()) {
            for (String marker : area.markers) {
                if (lower.contains(marker)) {
                    return Optional.of(area);
                }
            }
        }
        return Optional.empty();
    }
}
