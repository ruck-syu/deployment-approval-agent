package com.deployagent.observability;

import org.slf4j.MDC;

/**
 * The correlation id that ties logs and audit rows together. Each deployment has one; an HTTP request that
 * creates a deployment hands its own id to it, so the request's log lines and the workflow's share a trace.
 */
public final class TraceContext {

    public static final String MDC_KEY = "traceId";

    private TraceContext() {
    }

    /** An AutoCloseable whose close() does not throw, so it works in try-with-resources without a catch. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Unlike {@code MDC.putCloseable}, closing restores the previous id instead of removing it, so a request that
     * briefly works under a deployment's trace keeps its own trace for the rest of its log lines.
     */
    public static Scope open(String traceId) {
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, traceId);
        return () -> {
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        };
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }
}
