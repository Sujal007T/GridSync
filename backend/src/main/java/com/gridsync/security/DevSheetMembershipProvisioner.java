package com.gridsync.security;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Dev-only helper that auto-grants membership on the shared sample sheet.
 * Because this class is annotated with @Profile("dev"), Spring will not
 * instantiate or register it under prod or default profiles.
 */
@Component
@Profile("dev")
public class DevSheetMembershipProvisioner {

    private final SheetMemberRepository sheetMemberRepository;

    public DevSheetMembershipProvisioner(SheetMemberRepository sheetMemberRepository) {
        this.sheetMemberRepository = sheetMemberRepository;
    }

    public void grantDevSheetAccess(UUID sheetId, UUID userId) {
        if (!sheetMemberRepository.existsBySheetIdAndUserId(sheetId, userId)) {
            sheetMemberRepository.save(new SheetMemberEntity(sheetId, userId));
        }
    }
}
