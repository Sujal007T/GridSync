package com.gridsync.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;

/**
 * Wraps Redis pub/sub payloads with the originating traceId so backend-1 logs
 * and backend-2 listener logs share the same MDC traceId without changing the
 * STOMP message payload forwarded to WebSocket clients.
 */
public final class RedisTraceRelay {

    public record DecodedRelay<T>(String traceId, T payload) {}

    private RedisTraceRelay() {}

    public static <T> String wrap(ObjectMapper mapper, String fieldName, T payload) throws Exception {
        String traceId = TraceContext.currentOrGenerate();
        return mapper.writeValueAsString(Map.of(
                TraceContext.TRACE_ID, traceId,
                fieldName, payload
        ));
    }

    public static <T> DecodedRelay<T> unwrap(
            ObjectMapper mapper,
            String rawMessage,
            String fieldName,
            Class<T> clazz) throws Exception {
        JsonNode root = mapper.readTree(rawMessage);
        if (root.has(fieldName)) {
            String traceId = root.hasNonNull(TraceContext.TRACE_ID)
                    ? root.get(TraceContext.TRACE_ID).asText()
                    : null;
            T payload = mapper.treeToValue(root.get(fieldName), clazz);
            return new DecodedRelay<>(traceId, payload);
        }
        T payload = mapper.treeToValue(root, clazz);
        return new DecodedRelay<>(null, payload);
    }
}
