package com.gridsync.crdt;

import java.util.Locale;

public class CrdtMerger {
    
    // TODO(Phase 4): validate incoming HLC physical time at the WS boundary, reject don't clamp
    public static CellValue merge(CellValue a, CellValue b) {
        int cmp = a.hlc().compareTo(b.hlc());
        if (cmp != 0) {
            return cmp > 0 ? a : b;
        }
        // tie on identical HLC: replicaId as deterministic tiebreak (normalized lowercase lexicographic order matching TS)
        if (a.replicaId() != null && b.replicaId() != null) {
            return a.replicaId().toString().toLowerCase(Locale.ROOT)
                    .compareTo(b.replicaId().toString().toLowerCase(Locale.ROOT)) > 0 ? a : b;
        }
        return a.replicaId() != null ? a : b;
    }
}
