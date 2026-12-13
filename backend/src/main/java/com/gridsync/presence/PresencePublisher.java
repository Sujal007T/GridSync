package com.gridsync.presence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridsync.observability.RedisTraceRelay;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class PresencePublisher {

    private static final Logger log = LoggerFactory.getLogger(PresencePublisher.class);
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Counter publishErrorCounter;

    public PresencePublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.publishErrorCounter = Counter.builder("redis.presence.publish.errors")
                .description("Failed Redis pub/sub publishes on the ephemeral presence channel")
                .register(meterRegistry);
    }

    public void publish(PresenceEvent event) {
        try {
            String payload = RedisTraceRelay.wrap(objectMapper, "event", event);
            redisTemplate.convertAndSend("presence:" + event.sheetId(), payload);
        } catch (Exception e) {
            log.error("Failed to publish presence event to Redis for sheet {}", event.sheetId(), e);
            publishErrorCounter.increment();
        }
    }
}
