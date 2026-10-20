package com.deployagent.web;

import com.deployagent.observability.DeploymentMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

/**
 * Request filters, in this order: trace id, CORS, rate limit, body size.
 *
 * <p>CORS runs as a servlet filter rather than through Spring MVC so that it comes before the rate limiter: a 429
 * (or 413) without CORS headers would reach a GitHub Pages frontend as an opaque network error instead of a
 * readable message. It also refuses requests from unlisted origins before they do any work.
 */
@Configuration
public class WebConfig {

    private static final String API = "/api/*";

    @Bean
    FilterRegistrationBean<TraceIdFilter> traceIdFilter() {
        FilterRegistrationBean<TraceIdFilter> bean = new FilterRegistrationBean<>(new TraceIdFilter());
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return bean;
    }

    @Bean
    FilterRegistrationBean<CorsFilter> corsFilter(ApiProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.corsAllowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST"));
        cors.setAllowedHeaders(List.of(HttpHeaders.CONTENT_TYPE, TraceIdFilter.HEADER));
        cors.setExposedHeaders(List.of(TraceIdFilter.HEADER, HttpHeaders.LOCATION, HttpHeaders.RETRY_AFTER));
        cors.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        // A landing page can ping health to start waking the service before the user clicks through.
        source.registerCorsConfiguration("/actuator/health", cors);

        FilterRegistrationBean<CorsFilter> bean = new FilterRegistrationBean<>(new CorsFilter(source));
        bean.addUrlPatterns(API, "/actuator/health");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return bean;
    }

    @Bean
    @ConditionalOnProperty(name = "app.api.rate-limit.enabled", havingValue = "true", matchIfMissing = true)
    FilterRegistrationBean<RateLimitFilter> rateLimitFilter(ApiProperties properties, DeploymentMetrics metrics,
            ObjectMapper objectMapper, Clock clock) {
        ApiProperties.RateLimit limit = properties.rateLimit();
        RateLimiter limiter = new RateLimiter(limit.capacity(), limit.refillPerMinute(), clock);
        FilterRegistrationBean<RateLimitFilter> bean = new FilterRegistrationBean<>(
                new RateLimitFilter(limiter, metrics, objectMapper));
        bean.addUrlPatterns(API);
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 3);
        return bean;
    }

    @Bean
    FilterRegistrationBean<RequestSizeLimitFilter> requestSizeLimitFilter(ApiProperties properties,
            ObjectMapper objectMapper) {
        FilterRegistrationBean<RequestSizeLimitFilter> bean = new FilterRegistrationBean<>(
                new RequestSizeLimitFilter(properties.maxBodySize(), objectMapper));
        bean.addUrlPatterns(API);
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 4);
        return bean;
    }
}
