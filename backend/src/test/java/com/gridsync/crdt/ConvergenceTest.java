package com.gridsync.crdt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Convergence and cross-language conformance tests for CELL_SET operations.
 * Structural row/col ops remain frontend-only at Phase 9/10 and are explicitly out of scope.
 */
class ConvergenceTest {

    private record CellOp(String cellId, CellValue cellValue) {}

    private static final List<UUID> REPLICA_POOL = List.of(
        UUID.fromString("00000000-0000-0000-0000-00000000000a"),
        UUID.fromString("11111111-1111-1111-1111-111111111111"),
        UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff"),
        UUID.fromString("80000000-0000-0000-0000-000000000000"),
        UUID.fromString("abcdef12-3456-7890-abcd-ef1234567890"),
        UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
    );

    private List<CellOp> generateRandomCellOps(int count, long seed) {
        Random rng = new Random(seed);
        List<String> cellIds = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            cellIds.add("row-" + (i / 4) + ":col-" + (i % 4));
        }

        List<CellOp> ops = new ArrayList<>(count);
        long baseTime = 1_700_000_000_000L;
        Map<String, Integer> perReplicaClockCounters = new HashMap<>();

        for (int i = 0; i < count; i++) {
            String cellId = cellIds.get(rng.nextInt(cellIds.size()));
            // Narrow physicalTime bucket forces frequent same-HLC tiebreaks across different replicas,
            // while monotonic per-(replicaId, physicalTime) logicalCounter preserves HLC uniqueness within a replica.
            long physicalTime = baseTime + rng.nextInt(8);
            UUID replicaId = REPLICA_POOL.get(rng.nextInt(REPLICA_POOL.size()));
            String clockKey = replicaId.toString() + ":" + physicalTime;
            int logicalCounter = perReplicaClockCounters.getOrDefault(clockKey, 0);
            perReplicaClockCounters.put(clockKey, logicalCounter + 1);
            String value = "v-" + seed + "-" + i + "-" + rng.nextInt(10_000);

            HybridLogicalClock hlc = new HybridLogicalClock(physicalTime, logicalCounter, replicaId);
            ops.add(new CellOp(cellId, new CellValue(value, hlc, replicaId)));
        }
        return ops;
    }

    private void applyOps(Map<String, CellValue> state, List<CellOp> ops) {
        for (CellOp op : ops) {
            state.merge(op.cellId(), op.cellValue(), CrdtMerger::merge);
        }
    }

    private Map<String, String> serialize(Map<String, CellValue> state) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, CellValue> entry : state.entrySet()) {
            CellValue cv = entry.getValue();
            out.put(entry.getKey(), cv.value() + "@" + cv.hlc().physicalTime()
                + ":" + cv.hlc().logicalCounter() + ":" + cv.replicaId().toString());
        }
        return out;
    }

    @Test
    void convergesAcrossMultipleSeedsAndShuffles() {
        for (long seed = 1; seed <= 15; seed++) {
            List<CellOp> ops = generateRandomCellOps(200, seed);

            Map<String, CellValue> replicaA = new HashMap<>();
            Map<String, CellValue> replicaB = new HashMap<>();
            Map<String, CellValue> replicaC = new HashMap<>();

            // Replica A: original order
            applyOps(replicaA, ops);

            // Replica B: shuffled order with independent seed
            List<CellOp> shuffled = new ArrayList<>(ops);
            Collections.shuffle(shuffled, new Random(seed * 97 + 13));
            applyOps(replicaB, shuffled);

            // Replica C: shuffled + duplicate replays (idempotency check)
            List<CellOp> withDuplicates = new ArrayList<>(shuffled);
            withDuplicates.addAll(ops.subList(0, 50));
            Collections.shuffle(withDuplicates, new Random(seed * 193 + 5));
            applyOps(replicaC, withDuplicates);

            assertEquals(serialize(replicaA), serialize(replicaB),
                "Original and shuffled replicas diverged on seed " + seed);
            assertEquals(serialize(replicaA), serialize(replicaC),
                "Original and duplicate-replayed replicas diverged on seed " + seed);
        }
    }

    @Test
    void convergesWhenOfflineReplicaAppliesCatchUpOpsLate() {
        for (long seed = 101; seed <= 110; seed++) {
            List<CellOp> allOps = generateRandomCellOps(180, seed);
            List<CellOp> initialShared = allOps.subList(0, 40);
            List<CellOp> remoteOnlineOps = allOps.subList(40, 120);
            List<CellOp> localOfflineOps = allOps.subList(120, 180);

            Map<String, CellValue> onlineReplica = new HashMap<>();
            Map<String, CellValue> offlineReplica = new HashMap<>();

            // 1. Both replicas apply shared baseline before disconnect
            applyOps(onlineReplica, initialShared);
            applyOps(offlineReplica, initialShared);

            // 2. While offline, offlineReplica only applies local edits; onlineReplica continues
            applyOps(offlineReplica, localOfflineOps);
            applyOps(onlineReplica, remoteOnlineOps);

            // 3. Reconnect: offlineReplica receives missed remote ops late (shuffled catch-up)
            //    and replays its own queued local ops (lost-ack overlap); onlineReplica receives localOfflineOps late
            List<CellOp> lateCatchUp = new ArrayList<>(remoteOnlineOps);
            lateCatchUp.addAll(localOfflineOps.subList(0, 15));
            Collections.shuffle(lateCatchUp, new Random(seed * 41 + 3));
            applyOps(offlineReplica, lateCatchUp);

            List<CellOp> replayedOfflineQueue = new ArrayList<>(localOfflineOps);
            Collections.shuffle(replayedOfflineQueue, new Random(seed * 59 + 7));
            applyOps(onlineReplica, replayedOfflineQueue);

            assertEquals(serialize(onlineReplica), serialize(offlineReplica),
                "Online and offline-reconnected replicas diverged on seed " + seed);
        }
    }

    @Test
    void matchesSharedConformanceFixture() throws Exception {
        Path fixturePath = Path.of("../test-fixtures/crdt-conformance.json");
        if (!Files.exists(fixturePath)) {
            fixturePath = Path.of("test-fixtures/crdt-conformance.json");
        }
        assertTrue(Files.exists(fixturePath), "Shared fixture missing at " + fixturePath.toAbsolutePath());

        ObjectMapper mapper = new ObjectMapper();
        JsonNode root = mapper.readTree(Files.readString(fixturePath));
        JsonNode cases = root.get("cases");
        assertNotNull(cases);
        assertTrue(cases.size() >= 10, "Expected at least 10 conformance cases");

        for (JsonNode c : cases) {
            String name = c.get("name").asText();
            CellValue a = parseCellValue(c.get("a"));
            CellValue b = parseCellValue(c.get("b"));
            int expectedCompare = c.get("expectedCompare").asInt();
            String expectedWinner = c.get("expectedWinner").asText();

            int actualCompare = Integer.signum(a.hlc().compareTo(b.hlc()));
            assertEquals(expectedCompare, actualCompare, "HLC compareTo mismatch on case: " + name);

            CellValue expected = "a".equals(expectedWinner) ? a : b;
            CellValue merged = CrdtMerger.merge(a, b);
            assertEquals(expected, merged, "CrdtMerger.merge mismatch on case: " + name);
        }
    }

    private CellValue parseCellValue(JsonNode node) {
        JsonNode hlcNode = node.get("hlc");
        HybridLogicalClock hlc = new HybridLogicalClock(
            hlcNode.get("physicalTime").asLong(),
            hlcNode.get("logicalCounter").asInt(),
            UUID.fromString(hlcNode.get("replicaId").asText())
        );
        return new CellValue(
            node.get("value").asText(),
            hlc,
            UUID.fromString(node.get("replicaId").asText())
        );
    }
}
