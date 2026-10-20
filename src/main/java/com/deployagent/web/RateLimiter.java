package com.deployagent.web;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory token bucket per client key.
 *
 * <p>Deliberately simple: the demo runs as a single instance and losing the buckets on restart is harmless, so no
 * Redis or Bucket4j. Memory is bounded by {@link #MAX_TRACKED_CLIENTS}: when the map is full, buckets that have
 * refilled completely (they hold no state worth keeping) are dropped first, and if that is not enough the map is
 * cleared. Under a many-IP flood that briefly forgives everyone, which is the right trade on a 512 MB box; the
 * daily LLM cap still bounds cost.
 */
public class RateLimiter {

    static final int MAX_TRACKED_CLIENTS = 10_000;

    private final int capacity;
    private final double tokensPerMilli;
    private final Clock clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimiter(int capacity, int refillPerMinute, Clock clock) {
        this.capacity = capacity;
        this.tokensPerMilli = refillPerMinute / 60_000.0;
        this.clock = clock;
    }

    /** Takes one token for {@code key}. Empty if allowed, otherwise how long until a token is available. */
    public Optional<Duration> tryAcquire(String key) {
        long now = clock.millis();
        if (buckets.size() >= MAX_TRACKED_CLIENTS && !buckets.containsKey(key)) {
            evict(now);
        }
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(capacity, now));
        synchronized (bucket) {
            bucket.refill(now);
            if (bucket.tokens >= 1) {
                bucket.tokens -= 1;
                return Optional.empty();
            }
            // The epsilon absorbs floating-point drift, which would otherwise turn an exact 2000 ms into 2001 ms
            // and a Retry-After of 2 s into 3 s.
            double waitMillis = (1 - bucket.tokens) / tokensPerMilli;
            return Optional.of(Duration.ofMillis((long) Math.ceil(waitMillis - 1e-6)));
        }
    }

    int trackedClients() {
        return buckets.size();
    }

    private void evict(long now) {
        buckets.values().removeIf(b -> {
            synchronized (b) {
                b.refill(now);
                return b.tokens >= capacity;
            }
        });
        if (buckets.size() >= MAX_TRACKED_CLIENTS) {
            buckets.clear();
        }
    }

    private final class Bucket {
        double tokens;
        long refilledAt;

        Bucket(double tokens, long now) {
            this.tokens = tokens;
            this.refilledAt = now;
        }

        void refill(long now) {
            if (now > refilledAt) {
                tokens = Math.min(capacity, tokens + (now - refilledAt) * tokensPerMilli);
                refilledAt = now;
            }
        }
    }
}
