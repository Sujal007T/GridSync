package com.gridsync.sheet;

import com.gridsync.crdt.CellValue;
import com.gridsync.crdt.CrdtMerger;
import com.gridsync.persistence.GridStateEntity;
import com.gridsync.persistence.GridStateId;
import com.gridsync.persistence.GridStateRepository;
import com.gridsync.persistence.OpLogEntity;
import com.gridsync.persistence.OpLogRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

@Service
public class SheetService {

    private static final Logger log = LoggerFactory.getLogger(SheetService.class);

    private final OpLogRepository opLogRepository;
    private final GridStateRepository gridStateRepository;
    private final com.gridsync.history.SnapshotService snapshotService;
    private final ObjectMapper objectMapper;
    private final Counter opsAppliedCounter;
    private final Counter mergeConflictsCounter;

    public SheetService(
            OpLogRepository opLogRepository,
            GridStateRepository gridStateRepository,
            com.gridsync.history.SnapshotService snapshotService,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry) {
        this.opLogRepository = opLogRepository;
        this.gridStateRepository = gridStateRepository;
        this.snapshotService = snapshotService;
        this.objectMapper = objectMapper;
        this.opsAppliedCounter = Counter.builder("gridsync.ops.applied")
                .description("Total operations applied via applyOpTransactional")
                .register(meterRegistry);
        this.mergeConflictsCounter = Counter.builder("gridsync.merge.conflicts")
                .description("Merges against an existing contested grid_state row (excluding first inserts)")
                .register(meterRegistry);
    }

    @Transactional
    public void applyOpTransactional(Op op) {
        int inserted = opLogRepository.insertOpLogIfNotExists(
            op.sheetId(), op.opId(), op.opType(), op.payload(),
            op.hlc().physicalTime(), op.hlc().logicalCounter(), op.hlc().replicaId()
        );

        if (inserted == 0) {
            log.debug("Idempotent op duplicate ignored: sheetId={} opId={}", op.sheetId(), op.opId());
            return;
        }
        opsAppliedCounter.increment();

        if ("CELL_SET".equals(op.opType())) {
            try {
                JsonNode payloadNode = objectMapper.readTree(op.payload());
                UUID rowId = UUID.fromString(payloadNode.get("rowId").asText());
                UUID colId = UUID.fromString(payloadNode.get("colId").asText());
                String value = payloadNode.has("value") ? payloadNode.get("value").asText() : "";

                CellValue incomingCell = new CellValue(value, op.hlc(), op.hlc().replicaId());

                // First, attempt a blind insert. If it succeeds (returns 1), there was no previous state, and we won the race.
                int gridInserted = gridStateRepository.insertGridStateIfNotExists(
                    op.sheetId(), rowId, colId, value,
                    op.hlc().physicalTime(), op.hlc().logicalCounter(), op.hlc().replicaId()
                );

                if (gridInserted == 0) {
                    // A row already exists: count ONLY contested lock-and-merge operations, never uncontended first inserts.
                    GridStateEntity existing = gridStateRepository.findWithLockBySheetIdAndRowIdAndColId(op.sheetId(), rowId, colId)
                        .orElseThrow(() -> new IllegalStateException("Row was present but could not be locked."));

                    mergeConflictsCounter.increment();
                    CellValue merged = CrdtMerger.merge(existing.toCellValue(), incomingCell);
                    gridStateRepository.save(new GridStateEntity(op.sheetId(), rowId, colId, merged));
                    log.debug("Resolved contested cell merge: sheetId={} opId={} cell={}:{}", op.sheetId(), op.opId(), rowId, colId);
                } else {
                    log.debug("Applied first cell insert: sheetId={} opId={} cell={}:{}", op.sheetId(), op.opId(), rowId, colId);
                }

            } catch (Exception e) {
                throw new RuntimeException("Failed to process CELL_SET payload", e);
            }
        }

        try {
            if (java.util.concurrent.ThreadLocalRandom.current().nextInt(20) == 0) {
                snapshotService.createSnapshotIfNeeded(op.sheetId());
            }
        } catch (org.springframework.core.task.TaskRejectedException ignored) {
            // Queue is full, that's fine, we'll try again on a subsequent op
        }
    }
}
