package com.gridsync.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private static final UUID DEV_SHEET_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final JwtService jwtService;
    private final ObjectProvider<DevSheetMembershipProvisioner> devProvisionerProvider;
    private final Environment environment;

    public AuthController(
            JwtService jwtService,
            ObjectProvider<DevSheetMembershipProvisioner> devProvisionerProvider,
            Environment environment) {
        this.jwtService = jwtService;
        this.devProvisionerProvider = devProvisionerProvider;
        this.environment = environment;
    }

    /*
     * =========================================================================
     * WARNING — NOT PRODUCTION-READY AUTHENTICATION (DEMO / PORTFOLIO ONLY)
     * =========================================================================
     * This endpoint mints an unauthenticated JWT for a random UUID and, when the
     * "dev" Spring profile is active, auto-provisions SheetMemberEntity access to
     * the shared demo sheet (00000000-0000-0000-0000-000000000001).
     *
     * A real production deployment MUST replace this endpoint entirely with:
     *   1. Real user registration & identity verification (OAuth2/OIDC or salted
     *      Argon2/bcrypt password authentication).
     *   2. Verified identity claims from an auth provider before issuing JWTs.
     *   3. Explicit sheet creation / invite-based ACL workflows (zero automatic
     *      or self-service membership grants on a hardcoded sheet ID).
     * =========================================================================
     */
    @PostMapping("/dev-token")
    public ResponseEntity<Map<String, String>> getDevToken() {
        DevSheetMembershipProvisioner provisioner = devProvisionerProvider.getIfAvailable();
        boolean isDevOnly = environment.acceptsProfiles(Profiles.of("dev"))
                && !environment.acceptsProfiles(Profiles.of("prod", "production"));

        if (!isDevOnly || provisioner == null) {
            log.warn("Rejected /api/auth/dev-token request because 'dev' profile is not active (active profiles={})",
                    String.join(",", environment.getActiveProfiles()));
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(
                    Map.of("error", "Dev token provisioning is disabled outside the 'dev' Spring profile")
            );
        }

        UUID newUserId = UUID.randomUUID();
        String token = jwtService.generateDevToken(newUserId);
        provisioner.grantDevSheetAccess(DEV_SHEET_ID, newUserId);

        return ResponseEntity.ok(Map.of(
                "token", token,
                "userId", newUserId.toString(),
                "sheetId", DEV_SHEET_ID.toString()
        ));
    }
}
