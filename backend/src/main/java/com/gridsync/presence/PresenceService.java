package com.gridsync.presence;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class PresenceService {

    private static final Logger log = LoggerFactory.getLogger(PresenceService.class);
    private static final String KEY_PREFIX = "presence:state:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final PresencePublisher presencePublisher;
    private final long ttlSeconds;

    public PresenceService(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            PresencePublisher presencePublisher,
            @Value("${presence.ttl-seconds:30}") long ttlSeconds) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.presencePublisher = presencePublisher;
        this.ttlSeconds = ttlSeconds;
    }

    public long getTtlSeconds() {
        return ttlSeconds;
    }

    public PresenceEvent handlePresenceUpdate(UUID sheetId, UUID userId, PresenceUpdate update) {
        PresenceType type = update != null && update.type() != null ? update.type() : PresenceType.HEARTBEAT;
        String key = presenceKey(sheetId, userId);
        long now = System.currentTimeMillis();
        String color = PresenceColorPalette.colorForUser(userId);

        if (type == PresenceType.LEAVE) {
            try {
                redisTemplate.delete(key);
            } catch (Exception e) {
                log.warn("Failed to delete Redis presence key {} on LEAVE", key, e);
            }
            PresenceEvent leaveEvent = new PresenceEvent(sheetId, userId, PresenceType.LEAVE, null, null, color, now, ttlSeconds);
            presencePublisher.publish(leaveEvent);
            return leaveEvent;
        }

        String rowId = update != null ? update.rowId() : null;
        String colId = update != null ? update.colId() : null;

        // Preserve cursor coordinates across periodic HEARTBEAT frames if omitted
        if (type == PresenceType.HEARTBEAT && rowId == null && colId == null) {
            PresenceEvent existing = readKey(key);
            if (existing != null) {
                rowId = existing.rowId();
                colId = existing.colId();
            }
        }

        PresenceEvent event = new PresenceEvent(sheetId, userId, type, rowId, colId, color, now, ttlSeconds);
        try {
            String json = objectMapper.writeValueAsString(event);
            redisTemplate.opsForValue().set(key, json, Duration.ofSeconds(ttlSeconds));
        } catch (Exception e) {
            log.warn("Failed to store Redis presence key {}", key, e);
        }

        presencePublisher.publish(event);
        return event;
    }

    public void handleSessionDisconnect(UUID sheetId, UUID userId) {
        handlePresenceUpdate(sheetId, userId, new PresenceUpdate(PresenceType.LEAVE, null, null));
    }

    public List<PresenceEvent> getActivePresence(UUID sheetId) {
        String pattern = KEY_PREFIX + sheetId + ":*";
        List<String> keys = new ArrayList<>();
        try (Cursor<String> cursor = redisTemplate.scan(ScanOptions.scanOptions().match(pattern).count(100).build())) {
            while (cursor.hasNext()) {
                keys.add(cursor.next());
            }
        } catch (Exception e) {
            log.warn("Failed to scan Redis presence keys for sheet {}", sheetId, e);
            return List.of();
        }

        if (keys.isEmpty()) {
            return List.of();
        }

        List<String> values = redisTemplate.opsForValue().multiGet(keys);
        if (values == null) {
            return List.of();
        }

        List<PresenceEvent> active = new ArrayList<>();
        for (String json : values) {
            if (json == null) continue;
            try {
                active.add(objectMapper.readValue(json, PresenceEvent.class));
            } catch (Exception e) {
                log.warn("Failed to deserialize presence entry", e);
            }
        }
        return active;
    }

    private PresenceEvent readKey(String key) {
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json == null) return null;
            return objectMapper.readValue(json, PresenceEvent.class);
        } catch (Exception e) {
            return null;
        }
    }

    static String presenceKey(UUID sheetId, UUID userId) {
        return KEY_PREFIX + sheetId + ":" + userId;
    }
}
