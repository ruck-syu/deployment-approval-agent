package com.deployagent.web;

import com.deployagent.observability.TraceContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request a trace id (the caller's {@code X-Trace-Id} if it is well formed, otherwise a new one), puts it
 * in the logging MDC and echoes it in the response, so a user reporting a problem can quote it.
 */
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Trace-Id";
    // Also bounds what reaches the logs and the trace_id column (VARCHAR(64)).
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{8,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(HEADER);
        String traceId = incoming != null && VALID.matcher(incoming).matches()
                ? incoming : UUID.randomUUID().toString();
        response.setHeader(HEADER, traceId);
        try (var trace = TraceContext.open(traceId)) {
            chain.doFilter(request, response);
        }
    }
}
