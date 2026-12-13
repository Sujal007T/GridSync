package com.gridsync.presence;

public record PresenceUpdate(
    PresenceType type,
    String rowId,
    String colId
) {}
