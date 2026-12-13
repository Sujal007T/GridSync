package com.gridsync.security;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Shared authorization helper so every REST and WebSocket entry point consistently
 * validates JWT tokens and re-checks live sheet_members rows on every call.
 */
@Component
public class SheetMembershipGuard {

    private final JwtService jwtService;
    private final SheetMemberRepository sheetMemberRepository;

    public SheetMembershipGuard(JwtService jwtService, SheetMemberRepository sheetMemberRepository) {
        this.jwtService = jwtService;
        this.sheetMemberRepository = sheetMemberRepository;
    }

    /**
     * Validates Bearer JWT and current sheet membership.
     * Returns null when authorized, or 401/403 HttpStatus when rejected.
     */
    public HttpStatus checkRestAccess(UUID sheetId, String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return HttpStatus.UNAUTHORIZED;
        }
        UUID userId = jwtService.validateTokenAndGetUserId(authHeader.substring(7));
        if (userId == null) {
            return HttpStatus.UNAUTHORIZED;
        }
        if (!sheetMemberRepository.existsBySheetIdAndUserId(sheetId, userId)) {
            return HttpStatus.FORBIDDEN;
        }
        return null;
    }

    public void requireMember(UUID sheetId, UUID userId) {
        if (!sheetMemberRepository.existsBySheetIdAndUserId(sheetId, userId)) {
            throw new IllegalArgumentException("User does not have access to this sheet");
        }
    }
}
