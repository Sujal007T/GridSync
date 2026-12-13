package com.gridsync.presence;

import com.gridsync.observability.TraceContext;
import com.gridsync.security.JwtAuthInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class PresenceDisconnectListener {

    private static final Logger log = LoggerFactory.getLogger(PresenceDisconnectListener.class);
    private static final Pattern PRESENCE_TOPIC_PATTERN = Pattern.compile("^/topic/presence/([0-9a-fA-F-]+)$");

    private final PresenceSessionRegistry sessionRegistry;
    private final PresenceService presenceService;

    public PresenceDisconnectListener(PresenceSessionRegistry sessionRegistry, PresenceService presenceService) {
        this.sessionRegistry = sessionRegistry;
        this.presenceService = presenceService;
    }

    @EventListener
    public void handleSessionSubscribe(SessionSubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String destination = accessor.getDestination();
        if (destination == null) return;

        Matcher matcher = PRESENCE_TOPIC_PATTERN.matcher(destination);
        if (!matcher.matches()) return;

        if (accessor.getUser() instanceof JwtAuthInterceptor.UserPrincipal principal) {
            UUID sheetId = UUID.fromString(matcher.group(1));
            sessionRegistry.register(accessor.getSessionId(), sheetId, principal.getUserId());
        }
    }

    @EventListener
    public void handleSessionDisconnect(SessionDisconnectEvent event) {
        String sessionId = event.getSessionId();
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        Object rawTrace = accessor.getSessionAttributes() != null
                ? accessor.getSessionAttributes().get(TraceContext.TRACE_ID)
                : null;
        String traceId = (rawTrace instanceof String s && !s.isBlank()) ? s : TraceContext.currentOrGenerate();

        TraceContext.withTrace(traceId, () -> {
            Set<PresenceSessionRegistry.SheetUser> departed = sessionRegistry.unregisterSession(sessionId);
            for (PresenceSessionRegistry.SheetUser su : departed) {
                try {
                    presenceService.handleSessionDisconnect(su.sheetId(), su.userId());
                } catch (Exception e) {
                    log.warn("Failed to broadcast presence LEAVE for sheet {} user {} on disconnect",
                        su.sheetId(), su.userId(), e);
                }
            }
        });
    }
}
