package com.deployagent.web;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Limits for the public demo API.
 *
 * @param maxBodySize        largest request body accepted on {@code /api/**}; the biggest legitimate body is ~1.5 KB
 * @param corsAllowedOrigins origins (e.g. a GitHub Pages site) allowed to call the API from a browser; empty means
 *                           same-origin only
 */
@ConfigurationProperties("app.api")
public record ApiProperties(
        @DefaultValue("16KB") DataSize maxBodySize,
        @DefaultValue List<String> corsAllowedOrigins,
        @DefaultValue RateLimit rateLimit) {

    /**
     * Token bucket per client IP for write requests (POST/PUT/PATCH/DELETE under {@code /api}).
     *
     * @param capacity        burst size: writes a client can make at once
     * @param refillPerMinute sustained writes per minute once the burst is used
     */
    public record RateLimit(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("10") int capacity,
            @DefaultValue("10") int refillPerMinute) {

        public RateLimit {
            if (capacity < 1 || refillPerMinute < 1) {
                throw new IllegalArgumentException("app.api.rate-limit capacity and refill-per-minute must be >= 1");
            }
        }
    }
}
