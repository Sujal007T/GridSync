package com.gridsync.presence;

import com.gridsync.security.JwtService;
import com.gridsync.security.SheetMemberRepository;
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
    private final JwtService jwtService;
    private final SheetMemberRepository sheetMemberRepository;

    public PresenceRestController(
            PresenceService presenceService,
            JwtService jwtService,
            SheetMemberRepository sheetMemberRepository) {
        this.presenceService = presenceService;
        this.jwtService = jwtService;
        this.sheetMemberRepository = sheetMemberRepository;
    }

    @GetMapping("/{sheetId}/presence")
    public ResponseEntity<List<PresenceEvent>> getActivePresence(
            @PathVariable UUID sheetId,
            @RequestHeader(name = "Authorization", required = false) String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UUID userId = jwtService.validateTokenAndGetUserId(authHeader.substring(7));
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!sheetMemberRepository.existsBySheetIdAndUserId(sheetId, userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok(presenceService.getActivePresence(sheetId));
    }
}
