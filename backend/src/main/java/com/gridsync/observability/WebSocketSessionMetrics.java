package com.gridsync.observability;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Exposes per-node active WebSocket STOMP session count as Micrometer gauge
 * {@code gridsync.websocket.sessions}. Backed by a concurrent set of sessionIds
 * so duplicate or pre-auth disconnect events can never drive the count negative.
 */
@Component
public class WebSocketSessionMetrics {

    private static final Logger log = LoggerFactory.getLogger(WebSocketSessionMetrics.class);
    private final Set<String> activeSessionIds = ConcurrentHashMap.newKeySet();

    public WebSocketSessionMetrics(MeterRegistry meterRegistry) {
        Gauge.builder("gridsync.websocket.sessions", activeSessionIds, Set::size)
                .description("Active WebSocket STOMP sessions on this node")
                .register(meterRegistry);
    }

    @EventListener
    public void onSessionConnected(SessionConnectedEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = accessor.getSessionId();
        if (sessionId != null) {
            activeSessionIds.add(sessionId);
            String traceId = extractSessionTrace(accessor);
            TraceContext.withTrace(traceId, () ->
                    log.info("WebSocket session connected: sessionId={} activeCount={}", sessionId, activeSessionIds.size()));
        }
    }

    @EventListener
    public void onSessionDisconnect(SessionDisconnectEvent event) {
        String sessionId = event.getSessionId();
        if (sessionId != null) {
            activeSessionIds.remove(sessionId);
            StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
            String traceId = extractSessionTrace(accessor);
            TraceContext.withTrace(traceId, () ->
                    log.info("WebSocket session disconnected: sessionId={} activeCount={}", sessionId, activeSessionIds.size()));
        }
    }

    public int activeCount() {
        return activeSessionIds.size();
    }

    private String extractSessionTrace(StompHeaderAccessor accessor) {
        Map<String, Object> attrs = accessor.getSessionAttributes();
        if (attrs != null && attrs.get(TraceContext.TRACE_ID) instanceof String trace && !trace.isBlank()) {
            return trace;
        }
        return TraceContext.currentOrGenerate();
    }
}
