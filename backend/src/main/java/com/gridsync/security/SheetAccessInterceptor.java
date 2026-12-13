package com.gridsync.security;

import com.gridsync.observability.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class SheetAccessInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(SheetAccessInterceptor.class);
    private final SheetMemberRepository sheetMemberRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private static final Pattern SHEET_TOPIC_PATTERN = Pattern.compile("^/topic/sheet/([0-9a-fA-F-]+)$");
    private static final Pattern SHEET_APP_PATTERN = Pattern.compile("^/app/sheet/([0-9a-fA-F-]+)/op$");
    private static final Pattern PRESENCE_TOPIC_PATTERN = Pattern.compile("^/topic/presence/([0-9a-fA-F-]+)$");
    private static final Pattern PRESENCE_APP_PATTERN = Pattern.compile("^/app/sheet/([0-9a-fA-F-]+)/presence$");

    public SheetAccessInterceptor(SheetMemberRepository sheetMemberRepository, @Lazy SimpMessagingTemplate messagingTemplate) {
        this.sheetMemberRepository = sheetMemberRepository;
        this.messagingTemplate = messagingTemplate;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) return message;

        StompCommand cmd = accessor.getCommand();
        if (StompCommand.SUBSCRIBE.equals(cmd) || StompCommand.SEND.equals(cmd)) {
            String destination = accessor.getDestination();
            if (destination != null) {
                UUID sheetId = extractSheetId(destination, cmd);
                if (sheetId != null) {
                    JwtAuthInterceptor.UserPrincipal principal = (JwtAuthInterceptor.UserPrincipal) accessor.getUser();
                    if (principal == null) {
                        throw new IllegalArgumentException("User not authenticated");
                    }
                    if (!sheetMemberRepository.existsBySheetIdAndUserId(sheetId, principal.getUserId())) {
                        String opIdStr = StompCommand.SEND.equals(cmd)
                                ? StompPayloadHelper.extractOpIdOrUnknown(message)
                                : "unknown";
                        String traceId = TraceContext.currentOrGenerate();
                        log.warn("Rejected unauthorized STOMP {} dest={} user={} opId={} traceId={}",
                                cmd, destination, principal.getUserId(), opIdStr, traceId);
                        messagingTemplate.convertAndSendToUser(
                                principal.getName(),
                                "/queue/errors",
                                java.util.Map.of(
                                        "error", "User does not have access to this sheet",
                                        "opId", opIdStr,
                                        "traceId", traceId
                                )
                        );
                        throw new IllegalArgumentException("User does not have access to this sheet");
                    }
                }
            }
        }
        return message;
    }

    private UUID extractSheetId(String destination, StompCommand cmd) {
        Matcher primaryMatcher = StompCommand.SUBSCRIBE.equals(cmd)
            ? SHEET_TOPIC_PATTERN.matcher(destination)
            : SHEET_APP_PATTERN.matcher(destination);

        if (primaryMatcher.matches()) {
            return parseUuidOrNull(primaryMatcher.group(1));
        }

        Matcher presenceMatcher = StompCommand.SUBSCRIBE.equals(cmd)
            ? PRESENCE_TOPIC_PATTERN.matcher(destination)
            : PRESENCE_APP_PATTERN.matcher(destination);

        if (presenceMatcher.matches()) {
            return parseUuidOrNull(presenceMatcher.group(1));
        }
        return null;
    }

    private UUID parseUuidOrNull(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
