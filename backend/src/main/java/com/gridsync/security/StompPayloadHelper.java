package com.gridsync.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.messaging.Message;

final class StompPayloadHelper {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private StompPayloadHelper() {}

    static String extractOpIdOrUnknown(Message<?> message) {
        if (message.getPayload() instanceof byte[] bytes) {
            try {
                JsonNode root = OBJECT_MAPPER.readTree(bytes);
                if (root.has("opId") && !root.get("opId").isNull()) {
                    return root.get("opId").asText();
                }
            } catch (Exception ignored) {
                // Non-JSON or presence payload without opId; preserve default "unknown".
            }
        }
        return "unknown";
    }
}
