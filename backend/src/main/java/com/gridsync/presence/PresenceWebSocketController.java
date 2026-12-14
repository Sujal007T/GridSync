package com.gridsync.presence;

import com.gridsync.security.JwtAuthInterceptor;
import com.gridsync.security.SheetMembershipGuard;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.util.UUID;

@Controller
public class PresenceWebSocketController {

    private final PresenceService presenceService;
    private final PresenceSessionRegistry sessionRegistry;
    private final SheetMembershipGuard membershipGuard;

    public PresenceWebSocketController(
            PresenceService presenceService,
            PresenceSessionRegistry sessionRegistry,
            SheetMembershipGuard membershipGuard) {
        this.presenceService = presenceService;
        this.sessionRegistry = sessionRegistry;
        this.membershipGuard = membershipGuard;
    }

    @MessageMapping("/sheet/{sheetId}/presence")
    public void receivePresence(
            @DestinationVariable UUID sheetId,
            @Payload PresenceUpdate update,
            Principal principal,
            @Header(name = "simpSessionId", required = false) String sessionId) {
        if (!(principal instanceof JwtAuthInterceptor.UserPrincipal userPrincipal)) {
            throw new IllegalArgumentException("User not authenticated");
        }
        membershipGuard.requireMember(sheetId, userPrincipal.getUserId());
        if (update != null && update.type() != PresenceType.LEAVE) {
            sessionRegistry.register(sessionId, sheetId, userPrincipal.getUserId());
        }
        presenceService.handlePresenceUpdate(sheetId, userPrincipal.getUserId(), update);
    }
}
