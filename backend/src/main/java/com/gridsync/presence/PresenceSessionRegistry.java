package com.gridsync.presence;

import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class PresenceSessionRegistry {

    public record SheetUser(UUID sheetId, UUID userId) {}

    private final ConcurrentHashMap<String, Set<SheetUser>> sessionRegistrations = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SheetUser, Set<String>> userSessions = new ConcurrentHashMap<>();

    public void register(String sessionId, UUID sheetId, UUID userId) {
        if (sessionId == null || sheetId == null || userId == null) return;
        SheetUser key = new SheetUser(sheetId, userId);
        sessionRegistrations.computeIfAbsent(sessionId, k -> ConcurrentHashMap.newKeySet()).add(key);
        userSessions.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet()).add(sessionId);
    }

    /**
     * Unregisters a disconnected STOMP session and returns only the (sheetId, userId) pairs
     * that now have zero remaining active sessions.
     */
    public Set<SheetUser> unregisterSession(String sessionId) {
        if (sessionId == null) return Set.of();
        Set<SheetUser> registered = sessionRegistrations.remove(sessionId);
        if (registered == null || registered.isEmpty()) {
            return Set.of();
        }

        Set<SheetUser> fullyDisconnected = ConcurrentHashMap.newKeySet();
        for (SheetUser su : registered) {
            userSessions.computeIfPresent(su, (k, sessions) -> {
                sessions.remove(sessionId);
                if (sessions.isEmpty()) {
                    fullyDisconnected.add(su);
                    return null;
                }
                return sessions;
            });
        }
        return fullyDisconnected;
    }

    public boolean isEmpty() {
        return sessionRegistrations.isEmpty();
    }
}
