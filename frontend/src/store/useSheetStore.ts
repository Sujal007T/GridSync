import { create } from 'zustand';
import type { CellValue } from '../crdt/CellValue';
import { merge } from '../crdt/CrdtMerger';
import type { Op, OpLogDto } from '../api/stompClient';
import { stompClient } from '../api/stompClient';
import type { PresenceEvent } from '../api/presence';
import { PositionKey } from '../crdt/PositionKey';
import { enqueuePendingOp, removePendingOp } from '../api/offlineQueue';

const PERMANENT_REJECTION_PATTERNS = [
  'User does not have access to this sheet',
  'Payload exceeds maximum allowed size',
  'HLC physical time exceeds maximum allowed future skew',
  'Sheet ID mismatch in payload',
];

function isPermanentRejection(errorMessage: string): boolean {
  return PERMANENT_REJECTION_PATTERNS.some((pattern) => errorMessage.includes(pattern));
}

export interface RowCol {
  id: string; // UUID
  key: string; // PositionKey
}

export interface PresenceUser {
  userId: string;
  color: string;
  rowId: string | null;
  colId: string | null;
  lastSeenAt: number;
  ttlMs: number;
}

function buildPresenceByCell(
  users: Record<string, PresenceUser>,
  selfUserId: string | null
): Record<string, PresenceUser[]> {
  const byCell: Record<string, PresenceUser[]> = {};
  for (const user of Object.values(users)) {
    if (user.userId === selfUserId) continue;
    if (!user.rowId || !user.colId) continue;
    const cellId = `${user.rowId}:${user.colId}`;
    if (!byCell[cellId]) {
      byCell[cellId] = [];
    }
    byCell[cellId].push(user);
  }
  return byCell;
}

export interface SheetState {
  sheetId: string | null;
  replicaId: string | null;

  rows: RowCol[];
  cols: RowCol[];
  cells: Record<string, CellValue>; // key is `${rowId}:${colId}`

  error: string | null;
  optimisticRollbacks: Record<string, { cellId: string, previousValue: CellValue | null }>;

  // UI State for Virtualization Survival
  focusedCellId: string | null;
  draftEdits: Record<string, string>; // cellId -> string (in-progress edit)

  /** The highest op_log seq the client has successfully processed. Sent to catch-up endpoint on reconnect. */
  lastSeenSeq: number;

  historyMode: boolean;
  historyTimestamp: number | null;
  historyCells: Record<string, CellValue>;
  setHistoryMode: (enabled: boolean) => void;
  setHistoryState: (timestamp: number, cells: Record<string, CellValue>) => void;

  /** Ephemeral presence state indexed by userId and by `${rowId}:${colId}` (remote cursors). */
  presenceUsers: Record<string, PresenceUser>;
  presenceByCell: Record<string, PresenceUser[]>;
  applyPresenceEvent: (event: PresenceEvent, receivedAt?: number) => void;
  pruneExpiredPresence: (now?: number) => void;
  clearPresence: () => void;

  setSheetContext: (sheetId: string, replicaId: string) => void;
  seedGrid: (numRows: number, numCols: number) => void;

  setFocusedCell: (cellId: string | null) => void;
  setDraftEdit: (cellId: string, value: string) => void;
  cancelEdit: (cellId: string) => void;
  commitEdit: (cellId: string, rawOp: Op) => void;

  setCellValueOptimistic: (opId: string, rowId: string, colId: string, newValue: CellValue, rawOp: Op) => void;
  applyRemoteOp: (op: Op) => void;
  /** Replays a batch of catch-up ops received from the REST endpoint on reconnect. */
  applyCatchUpOps: (ops: OpLogDto[]) => void;
  handleOpError: (opId: string, errorMessage: string) => void;
  updateLastSeenSeq: (seq: number) => void;
}

export const useSheetStore = create<SheetState>((set, get) => ({
  sheetId: null,
  replicaId: null,
  rows: [],
  cols: [],
  cells: {},
  error: null,
  optimisticRollbacks: {},

  focusedCellId: null,
  draftEdits: {},
  lastSeenSeq: 0,

  historyMode: false,
  historyTimestamp: null,
  historyCells: {},

  presenceUsers: {},
  presenceByCell: {},

  setHistoryMode: (enabled) => set({ historyMode: enabled, historyTimestamp: enabled ? get().historyTimestamp : null }),
  setHistoryState: (timestamp, cells) => set({ historyTimestamp: timestamp, historyCells: cells }),

  applyPresenceEvent: (event, receivedAt) => {
    const now = receivedAt ?? Date.now();
    set((state) => {
      const nextUsers = { ...state.presenceUsers };
      if (event.type === 'LEAVE') {
        if (!nextUsers[event.userId]) {
          return state;
        }
        delete nextUsers[event.userId];
      } else {
        const existing = nextUsers[event.userId];
        const rowId = event.type === 'HEARTBEAT' ? (event.rowId ?? existing?.rowId ?? null) : event.rowId;
        const colId = event.type === 'HEARTBEAT' ? (event.colId ?? existing?.colId ?? null) : event.colId;
        const ttlMs = (event.ttlSeconds > 0 ? event.ttlSeconds : 30) * 1000;
        nextUsers[event.userId] = {
          userId: event.userId,
          color: event.color || existing?.color || '#1a73e8',
          rowId,
          colId,
          lastSeenAt: now,
          ttlMs,
        };
      }
      return {
        presenceUsers: nextUsers,
        presenceByCell: buildPresenceByCell(nextUsers, state.replicaId),
      };
    });
  },

  pruneExpiredPresence: (now = Date.now()) => {
    set((state) => {
      let removed = false;
      const nextUsers: Record<string, PresenceUser> = {};
      for (const [userId, user] of Object.entries(state.presenceUsers)) {
        if (now - user.lastSeenAt > user.ttlMs) {
          removed = true;
        } else {
          nextUsers[userId] = user;
        }
      }
      if (!removed) {
        return state;
      }
      return {
        presenceUsers: nextUsers,
        presenceByCell: buildPresenceByCell(nextUsers, state.replicaId),
      };
    });
  },

  clearPresence: () => set({ presenceUsers: {}, presenceByCell: {} }),

  setSheetContext: (sheetId, replicaId) => set({ sheetId, replicaId }),

  seedGrid: (numRows, numCols) => {
    // Gate to DEV only
    if (!import.meta.env.DEV) {
      console.error("seedGrid is a dev-only tool and cannot be run in production.");
      return;
    }

    // Generate Rows
    let lastRowKey = "";
    const newRows: RowCol[] = [];
    for (let i = 0; i < numRows; i++) {
      lastRowKey = PositionKey.generate(lastRowKey, "");
      // Deterministic valid UUID for row i:
      const hexId = i.toString(16).padStart(12, '0');
      newRows.push({ id: `11111111-1111-1111-1111-${hexId}`, key: lastRowKey });
    }

    // Generate Cols
    let lastColKey = "";
    const newCols: RowCol[] = [];
    for (let i = 0; i < numCols; i++) {
      lastColKey = PositionKey.generate(lastColKey, "");
      // Deterministic valid UUID for col i:
      const hexId = i.toString(16).padStart(12, '0');
      newCols.push({ id: `22222222-2222-2222-2222-${hexId}`, key: lastColKey });
    }

    set({ rows: newRows, cols: newCols });
  },

  setFocusedCell: (cellId) => {
    set({ focusedCellId: cellId });
    if (!get().sheetId) return;
    if (cellId) {
      const [rowId, colId] = cellId.split(':');
      stompClient.sendPresenceCursor?.(rowId ?? null, colId ?? null);
    } else {
      stompClient.sendPresenceCursor?.(null, null);
    }
  },

  setDraftEdit: (cellId, value) => set((state) => ({
    draftEdits: { ...state.draftEdits, [cellId]: value }
  })),

  cancelEdit: (cellId) => set((state) => {
    const newDrafts = { ...state.draftEdits };
    delete newDrafts[cellId];
    return { draftEdits: newDrafts };
  }),

  commitEdit: (cellId, rawOp) => {
    const state = get();
    const newValueStr = state.draftEdits[cellId];
    if (newValueStr === undefined) return;

    const [rowId, colId] = cellId.split(':');
    const newValue: CellValue = {
      value: newValueStr,
      hlc: rawOp.hlc,
      replicaId: rawOp.hlc.replicaId
    };

    // Apply optimistically
    get().setCellValueOptimistic(rawOp.opId, rowId, colId, newValue, rawOp);

    // Clear draft edit
    get().cancelEdit(cellId);
  },

  setCellValueOptimistic: (opId, rowId, colId, newValue, rawOp) => {
    const cellId = `${rowId}:${colId}`;
    const previousValue = get().cells[cellId] || null;

    set((state) => ({
      cells: {
        ...state.cells,
        [cellId]: newValue
      },
      optimisticRollbacks: {
        ...state.optimisticRollbacks,
        [opId]: { cellId, previousValue }
      },
      error: null
    }));

    // Write to IndexedDB BEFORE sending over STOMP so that if the tab crashes
    // mid-send, the op survives and will be replayed on next reconnect.
    enqueuePendingOp(rawOp).catch(err =>
      console.error('[OfflineQueue] Failed to enqueue op:', err)
    );

    stompClient.sendOp(rawOp);
  },

  applyRemoteOp: (op: Op) => {
    console.log("applyRemoteOp fired!", op);
    
    // 1. Process standard CRDT merge (same logic as local commitEdit)
    const payload = JSON.parse(op.payload);
    const rowId = payload.rowId;
    const colId = payload.colId;
    const cellId = `${rowId}:${colId}`;

    const incomingCellValue: CellValue = {
      value: payload.value,
      hlc: op.hlc,
      replicaId: op.hlc.replicaId
    };

    set((state) => {
      const existing = state.cells[cellId];
      const merged = existing ? merge(existing, incomingCellValue) : incomingCellValue;

      const newRollbacks = { ...state.optimisticRollbacks };
      if (newRollbacks[op.opId]) {
        delete newRollbacks[op.opId];
      }

      return {
        cells: {
          ...state.cells,
          [cellId]: merged
        },
        optimisticRollbacks: newRollbacks
      };
    });

    // Remove from the IndexedDB queue — the server has acknowledged this op
    // (either directly, or via the catch-up replay broadcast).
    removePendingOp(op.opId).catch(err =>
      console.error('[OfflineQueue] Failed to remove op:', err)
    );
  },

  applyCatchUpOps: (ops: OpLogDto[]) => {
    // Convert each OpLogDto to the Op shape and apply through the same CrdtMerger path.
    // Commutativity of merge() means applying in any order converges to the same state.
    for (const dto of ops) {
      const op: Op = {
        sheetId: get().sheetId ?? '',
        opId: dto.opId,
        opType: dto.opType,
        payload: dto.payload,
        hlc: {
          physicalTime: dto.hlcPhysical,
          logicalCounter: dto.hlcLogical,
          replicaId: dto.replicaId
        } as any
      };
      get().applyRemoteOp(op);
    }
    // Update lastSeenSeq to the highest seq in this batch
    if (ops.length > 0) {
      const maxSeq = Math.max(...ops.map(o => o.seq));
      get().updateLastSeenSeq(maxSeq);
    }
  },

  handleOpError: (opId: string, errorMessage: string) => {
    if (opId && opId !== 'unknown' && isPermanentRejection(errorMessage)) {
      removePendingOp(opId).catch(err =>
        console.error('[OfflineQueue] Failed to evict permanently rejected op:', err)
      );
    }

    set((state) => {
      const rollbackTarget = state.optimisticRollbacks[opId];
      if (!rollbackTarget) {
        console.warn(`Cannot rollback opId ${opId}, no rollback state found.`);
        return { error: errorMessage };
      }

      const { cellId, previousValue } = rollbackTarget;
      const newCells = { ...state.cells };

      if (previousValue === null) {
        delete newCells[cellId];
      } else {
        newCells[cellId] = previousValue;
      }

      const newRollbacks = { ...state.optimisticRollbacks };
      delete newRollbacks[opId];

      return {
        cells: newCells,
        optimisticRollbacks: newRollbacks,
        error: errorMessage
      };
    });
  },

  updateLastSeenSeq: (seq: number) => {
    set((state) => ({
      lastSeenSeq: Math.max(state.lastSeenSeq, seq)
    }));
    stompClient.updateLastSeenSeq(seq);
  }
}));
