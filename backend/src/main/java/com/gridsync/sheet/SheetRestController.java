package com.gridsync.sheet;

import com.gridsync.persistence.OpLogDto;
import com.gridsync.persistence.OpLogRepository;
import com.gridsync.security.SheetMembershipGuard;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * REST controller for sheet catch-up and initial-load operations.
 *
 * Auth pattern: reads Authorization header directly (same as SheetAccessInterceptor for STOMP),
 * validates with JwtService, checks SheetMemberRepository — this endpoint is NOT exempt from
 * authorization just because it's REST rather than STOMP.
 */
@RestController
@RequestMapping("/api/sheets")
public class SheetRestController {

    private final OpLogRepository opLogRepository;
    private final SheetMembershipGuard membershipGuard;
    private final com.gridsync.history.ReplayService replayService;

    public SheetRestController(OpLogRepository opLogRepository,
                                SheetMembershipGuard membershipGuard,
                                com.gridsync.history.ReplayService replayService) {
        this.opLogRepository = opLogRepository;
        this.membershipGuard = membershipGuard;
        this.replayService = replayService;
    }

    /**
     * Catch-up endpoint: returns all ops for {@code sheetId} with seq > {@code sinceSeq},
     * ordered by seq ascending. The client calls this on reconnect with its lastSeenSeq.
     *
     * Uses the (sheet_id, seq) index from Phase 3's V2 migration for efficient range scans.
     *
     * @param sheetId   the sheet to catch up on
     * @param sinceSeq  the last seq the client has seen (exclusive lower bound), defaults to 0
     * @param authHeader the Bearer JWT token
     * @return ordered list of op DTOs, or 401/403 if unauthorized
     */
    @GetMapping("/{sheetId}/ops")
    public ResponseEntity<List<OpLogDto>> getCatchUpOps(
            @PathVariable UUID sheetId,
            @RequestParam(name = "sinceSeq", defaultValue = "0") long sinceSeq,
            @RequestHeader(name = "Authorization", required = false) String authHeader) {

        HttpStatus rejection = membershipGuard.checkRestAccess(sheetId, authHeader);
        if (rejection != null) {
            return ResponseEntity.status(rejection).build();
        }

        List<OpLogDto> ops = opLogRepository
                .findBySheetIdAndSeqGreaterThanOrderBySeqAsc(sheetId, sinceSeq)
                .stream()
                .map(e -> e.toDto())
                .toList();

        return ResponseEntity.ok(ops);
    }
    @GetMapping("/{sheetId}/history/timeline")
    public ResponseEntity<List<Long>> getHistoryTimeline(
            @PathVariable UUID sheetId,
            @RequestHeader(name = "Authorization", required = false) String authHeader) {
        
        HttpStatus rejection = membershipGuard.checkRestAccess(sheetId, authHeader);
        if (rejection != null) {
            return ResponseEntity.status(rejection).build();
        }

        List<Long> timestamps = opLogRepository
                .findDistinctHlcPhysicalBySheetIdOrderByHlcPhysicalDesc(sheetId, org.springframework.data.domain.PageRequest.of(0, 50))
                .getContent();

        return ResponseEntity.ok(timestamps);
    }

    @GetMapping("/{sheetId}/history")
    public ResponseEntity<List<com.gridsync.persistence.GridStateEntity>> getHistoryAt(
            @PathVariable UUID sheetId,
            @RequestParam(name = "at") long targetTimestamp,
            @RequestHeader(name = "Authorization", required = false) String authHeader) {
        
        HttpStatus rejection = membershipGuard.checkRestAccess(sheetId, authHeader);
        if (rejection != null) {
            return ResponseEntity.status(rejection).build();
        }

        List<com.gridsync.persistence.GridStateEntity> rebuiltState = replayService.rebuildState(sheetId, targetTimestamp);
        return ResponseEntity.ok(rebuiltState);
    }
}
