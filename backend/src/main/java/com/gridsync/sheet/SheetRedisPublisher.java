package com.gridsync.sheet;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridsync.observability.RedisTraceRelay;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class SheetRedisPublisher {

    private static final Logger log = LoggerFactory.getLogger(SheetRedisPublisher.class);
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Counter publishErrorCounter;

    public SheetRedisPublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.publishErrorCounter = Counter.builder("redis.publish.errors")
                .description("Failed Redis pub/sub publishes on the durable op channel")
                .register(meterRegistry);
    }

    public void publish(Op op) {
        try {
            String payload = RedisTraceRelay.wrap(objectMapper, "op", op);
            redisTemplate.convertAndSend("sheet:" + op.sheetId(), payload);
            log.debug("Published op to Redis: sheetId={} opId={}", op.sheetId(), op.opId());
        } catch (Exception e) {
            log.error("Failed to publish op to Redis for sheet {} opId={}", op.sheetId(), op.opId(), e);
            publishErrorCounter.increment();
        }
    }
}
