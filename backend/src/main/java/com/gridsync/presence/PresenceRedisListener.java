package com.gridsync.presence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridsync.observability.RedisTraceRelay;
import com.gridsync.observability.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

@Component
public class PresenceRedisListener {

    private static final Logger log = LoggerFactory.getLogger(PresenceRedisListener.class);
    private final SimpMessagingTemplate messagingTemplate;
    private final ObjectMapper objectMapper;

    public PresenceRedisListener(SimpMessagingTemplate messagingTemplate, ObjectMapper objectMapper) {
        this.messagingTemplate = messagingTemplate;
        this.objectMapper = objectMapper;
    }

    public void receiveMessage(String message) {
        try {
            RedisTraceRelay.DecodedRelay<PresenceEvent> decoded = RedisTraceRelay.unwrap(objectMapper, message, "event", PresenceEvent.class);
            PresenceEvent event = decoded.payload();
            String traceId = decoded.traceId() != null ? decoded.traceId() : TraceContext.newTraceId();
            TraceContext.withTrace(traceId, () ->
                    messagingTemplate.convertAndSend("/topic/presence/" + event.sheetId(), event));
        } catch (Exception e) {
            log.error("Failed to process Redis presence message", e);
        }
    }
}
