package com.deployagent.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

    /** A clock the test moves by hand. */
    static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-03-10T10:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    final TestClock clock = new TestClock();
    // Burst of 3, then one write every 6 seconds.
    final RateLimiter limiter = new RateLimiter(3, 10, clock);

    @Test
    void allowsTheBurstThenRefusesWithTheWaitUntilTheNextToken() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("a")).isEmpty();
        }
        assertThat(limiter.tryAcquire("a")).contains(Duration.ofSeconds(6));

        clock.advance(Duration.ofSeconds(4));
        assertThat(limiter.tryAcquire("a")).contains(Duration.ofSeconds(2));
    }

    @Test
    void refillsAtTheConfiguredRateUpToTheCapacity() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("a");
        }
        clock.advance(Duration.ofSeconds(6));
        assertThat(limiter.tryAcquire("a")).isEmpty();
        assertThat(limiter.tryAcquire("a")).isPresent();

        clock.advance(Duration.ofHours(1));
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("a")).as("idle time never banks more than the burst").isEmpty();
        }
        assertThat(limiter.tryAcquire("a")).isPresent();
    }

    @Test
    void eachClientHasItsOwnBucket() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("a");
        }
        assertThat(limiter.tryAcquire("a")).isPresent();
        assertThat(limiter.tryAcquire("b")).isEmpty();
    }

    @Test
    void memoryStaysBoundedByDroppingIdleBucketsFirst() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("busy");
        }
        for (int i = 1; i < RateLimiter.MAX_TRACKED_CLIENTS; i++) {
            limiter.tryAcquire("client-" + i);
        }
        assertThat(limiter.trackedClients()).isEqualTo(RateLimiter.MAX_TRACKED_CLIENTS);

        // One write each has refilled after 6 s, so those buckets are full again and safe to forget.
        clock.advance(Duration.ofSeconds(6));
        assertThat(limiter.tryAcquire("newcomer")).isEmpty();

        assertThat(limiter.trackedClients()).isEqualTo(2);
        assertThat(limiter.tryAcquire("busy")).as("a client still being limited keeps its state").isEmpty();
        assertThat(limiter.tryAcquire("busy")).isPresent();
    }
}
