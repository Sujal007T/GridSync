package com.gridsync.sheet;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridsync.observability.RedisTraceRelay;
import com.gridsync.observability.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

@Component
public class SheetRedisListener {

    private static final Logger log = LoggerFactory.getLogger(SheetRedisListener.class);
    private final SimpMessagingTemplate messagingTemplate;
    private final ObjectMapper objectMapper;

    public SheetRedisListener(SimpMessagingTemplate messagingTemplate, ObjectMapper objectMapper) {
        this.messagingTemplate = messagingTemplate;
        this.objectMapper = objectMapper;
    }

    public void receiveMessage(String message) {
        try {
            RedisTraceRelay.DecodedRelay<Op> decoded = RedisTraceRelay.unwrap(objectMapper, message, "op", Op.class);
            Op op = decoded.payload();
            String traceId = decoded.traceId() != null ? decoded.traceId() : TraceContext.newTraceId();
            TraceContext.withTrace(traceId, () -> {
                String destination = "/topic/sheet/" + op.sheetId();
                messagingTemplate.convertAndSend(destination, op);
                log.info("Relayed op from Redis to local STOMP clients: sheetId={} opId={}", op.sheetId(), op.opId());
            });
        } catch (Exception e) {
            log.error("Failed to process Redis message", e);
        }
    }
}
