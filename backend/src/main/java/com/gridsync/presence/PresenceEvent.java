package com.gridsync.presence;

import java.util.UUID;

public record PresenceEvent(
    UUID sheetId,
    UUID userId,
    PresenceType type,
    String rowId,
    String colId,
    String color,
    long timestamp,
    long ttlSeconds
) {}
