package com.gridsync.presence;

import java.util.List;
import java.util.UUID;

public final class PresenceColorPalette {

    private static final List<String> COLORS = List.of(
        "#E53935",
        "#1E88E5",
        "#43A047",
        "#FB8C00",
        "#8E24AA",
        "#00897B",
        "#D81B60",
        "#3949AB",
        "#6D4C41",
        "#039BE5"
    );

    private PresenceColorPalette() {}

    public static String colorForUser(UUID userId) {
        int index = Math.floorMod(userId.toString().hashCode(), COLORS.size());
        return COLORS.get(index);
    }
}
