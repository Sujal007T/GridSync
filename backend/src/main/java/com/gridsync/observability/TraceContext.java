package com.gridsync.observability;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * Shared SLF4J MDC helper propagating traceId, sessionId, and nodeId across
 * HTTP filters, STOMP channels, and cross-node Redis pub/sub listeners.
 */
public final class TraceContext {

    public static final String TRACE_ID = "traceId";
    public static final String NODE_ID = "nodeId";
    public static final String SESSION_ID = "sessionId";
    public static final String TRACE_HEADER = "X-Trace-Id";

    private static final String NODE = resolveNodeId();

    private TraceContext() {}

    public static String nodeId() {
        return NODE;
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    public static String currentTraceId() {
        return MDC.get(TRACE_ID);
    }

    public static String currentOrGenerate() {
        String existing = MDC.get(TRACE_ID);
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        String created = newTraceId();
        MDC.put(TRACE_ID, created);
        MDC.put(NODE_ID, NODE);
        return created;
    }

    public static void bind(String traceId, String sessionId) {
        String resolvedTrace = (traceId != null && !traceId.isBlank()) ? traceId : newTraceId();
        MDC.put(TRACE_ID, resolvedTrace);
        MDC.put(NODE_ID, NODE);
        if (sessionId != null && !sessionId.isBlank()) {
            MDC.put(SESSION_ID, sessionId);
        } else {
            MDC.remove(SESSION_ID);
        }
    }

    public static void clear() {
        MDC.remove(TRACE_ID);
        MDC.remove(NODE_ID);
        MDC.remove(SESSION_ID);
    }

    public static void withTrace(String traceId, Runnable action) {
        String prevTrace = MDC.get(TRACE_ID);
        String prevNode = MDC.get(NODE_ID);
        String prevSession = MDC.get(SESSION_ID);
        try {
            bind(traceId, prevSession);
            action.run();
        } finally {
            if (prevTrace != null) MDC.put(TRACE_ID, prevTrace); else MDC.remove(TRACE_ID);
            if (prevNode != null) MDC.put(NODE_ID, prevNode); else MDC.remove(NODE_ID);
            if (prevSession != null) MDC.put(SESSION_ID, prevSession); else MDC.remove(SESSION_ID);
        }
    }

    private static String resolveNodeId() {
        String host = System.getenv("HOSTNAME");
        if (host != null && !host.isBlank()) {
            return host;
        }
        return "local";
    }
}
