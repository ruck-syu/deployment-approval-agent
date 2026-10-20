package com.deployagent.web;

import com.deployagent.observability.DeploymentMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Per-IP limit on API writes. Reads are not limited: the UI polls them, and the uptime pinger must never be refused.
 *
 * <p>The client IP is {@code getRemoteAddr()}. With {@code server.forward-headers-strategy=native}, Tomcat replaces it
 * with the X-Forwarded-For address only when the connection comes from an internal proxy (Render's load balancer),
 * so a client cannot pick its own bucket by sending the header.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final RateLimiter limiter;
    private final DeploymentMetrics metrics;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimiter limiter, DeploymentMetrics metrics, ObjectMapper objectMapper) {
        this.limiter = limiter;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return READ_METHODS.contains(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<Duration> retryAfter = limiter.tryAcquire(request.getRemoteAddr());
        if (retryAfter.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        long seconds = Math.max(1, (retryAfter.get().toMillis() + 999) / 1000);
        log.warn("Rate limited {} {} from {}", request.getMethod(), request.getRequestURI(), request.getRemoteAddr());
        metrics.rateLimited();
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
        ProblemResponses.write(response, objectMapper, HttpStatus.TOO_MANY_REQUESTS,
                "Too many write requests from your address; try again in " + seconds + " s");
    }
}
