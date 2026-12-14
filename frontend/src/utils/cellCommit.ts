import { v4 as uuidv4 } from 'uuid';
import type { Op } from '../api/stompClient';
import { HybridLogicalClock } from '../crdt/HybridLogicalClock';
import { useSheetStore } from '../store/useSheetStore';

/**
 * Commits the active draft for `cellId` through the single canonical
 * `useSheetStore.commitEdit` -> `setCellValueOptimistic` -> IndexedDB / STOMP path.
 * Shared by both `Cell.tsx` inline editing and `FormulaBar.tsx` so neither can
 * diverge or race optimistic rollback entries.
 */
export function commitCellDraft(cellId: string): boolean {
  const { sheetId, replicaId, draftEdits, historyMode, cancelEdit, commitEdit } = useSheetStore.getState();
  if (historyMode) {
    return false;
  }
  const draftValue = draftEdits[cellId];
  if (draftValue === undefined) {
    return false;
  }
  if (!sheetId || !replicaId) {
    console.error('[Cell] Cannot commit edit: sheetId/replicaId not initialized.');
    cancelEdit(cellId);
    return false;
  }

  const [rowId, colId] = cellId.split(':');
  if (!rowId || !colId) {
    cancelEdit(cellId);
    return false;
  }

  const rawOp: Op = {
    sheetId,
    opId: uuidv4(),
    opType: 'CELL_SET',
    payload: JSON.stringify({ rowId, colId, value: draftValue }),
    hlc: HybridLogicalClock.now(replicaId),
  };
  commitEdit(cellId, rawOp);
  return true;
}
