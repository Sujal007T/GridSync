package com.gridsync.presence;

import com.gridsync.security.SheetMembershipGuard;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/sheets")
public class PresenceRestController {

    private final PresenceService presenceService;
    private final SheetMembershipGuard membershipGuard;

    public PresenceRestController(
            PresenceService presenceService,
            SheetMembershipGuard membershipGuard) {
        this.presenceService = presenceService;
        this.membershipGuard = membershipGuard;
    }

    @GetMapping("/{sheetId}/presence")
    public ResponseEntity<List<PresenceEvent>> getActivePresence(
            @PathVariable UUID sheetId,
            @RequestHeader(name = "Authorization", required = false) String authHeader) {
        HttpStatus rejection = membershipGuard.checkRestAccess(sheetId, authHeader);
        if (rejection != null) {
            return ResponseEntity.status(rejection).build();
        }
        return ResponseEntity.ok(presenceService.getActivePresence(sheetId));
    }
}
