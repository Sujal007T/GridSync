import React, { useEffect, useRef } from 'react';
import { useSheetStore } from '../store/useSheetStore';
import type { Op } from '../api/stompClient';
import { HybridLogicalClock } from '../crdt/HybridLogicalClock';
import { v4 as uuidv4 } from 'uuid';

interface CellProps {
  rowId: string;
  colId: string;
  style?: React.CSSProperties;
}

export const Cell: React.FC<CellProps> = ({ rowId, colId, style }) => {
  const cellId = `${rowId}:${colId}`;
  
  const historyMode = useSheetStore(state => state.historyMode);
  const cellValue = useSheetStore(state => historyMode ? state.historyCells[cellId] : state.cells[cellId]);
  const draftEdit = useSheetStore(state => state.draftEdits[cellId]);
  const focusedCellId = useSheetStore(state => state.focusedCellId);
  const isFocused = focusedCellId === cellId;
  const remoteCursors = useSheetStore(state => state.presenceByCell[cellId]);
  const primaryRemote = remoteCursors && remoteCursors.length > 0 ? remoteCursors[0] : undefined;
  // Optional: check if this specific cell has a rollback waiting (optimistic)
  const isOptimistic = useSheetStore(state => 
    Object.values(state.optimisticRollbacks).some(r => r.cellId === cellId)
  );

  const { setFocusedCell, setDraftEdit, cancelEdit, commitEdit } = useSheetStore.getState();
  
  const isEditing = draftEdit !== undefined && !historyMode;
  
  const cellRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);

  // Restore focus if this cell is currently the focused one in the store
  useEffect(() => {
    if (isFocused) {
      if (isEditing && inputRef.current) {
        inputRef.current.focus();
      } else if (cellRef.current) {
        cellRef.current.focus();
      }
    }
  }, [isFocused, isEditing]);

  const handleDoubleClick = () => {
    if (historyMode) return;
    const { sheetId, replicaId } = useSheetStore.getState();
    if (!sheetId || !replicaId) {
      console.warn('[Cell] Ignoring edit before sheet session is initialized.');
      return;
    }
    if (!isEditing) {
      setDraftEdit(cellId, cellValue?.value || "");
      setFocusedCell(cellId);
    }
  };

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (isEditing) {
      if (e.key === 'Enter') {
        const { sheetId, replicaId } = useSheetStore.getState();
        if (!sheetId || !replicaId) {
          console.error('[Cell] Cannot commit edit: sheetId/replicaId not initialized.');
          cancelEdit(cellId);
          return;
        }
        const rawOp: Op = {
          sheetId,
          opId: uuidv4(),
          opType: 'CELL_SET',
          payload: JSON.stringify({ rowId, colId, value: draftEdit }),
          hlc: HybridLogicalClock.now(replicaId)
        };
        commitEdit(cellId, rawOp);
        
        // Move focus down after enter (optional, typical spreadsheet behavior)
        moveFocus(1, 0);
      } else if (e.key === 'Escape') {
        cancelEdit(cellId);
        cellRef.current?.focus();
      }
      return;
    }

    if (e.key === 'Enter') {
      if (historyMode) return;
      const { sheetId, replicaId } = useSheetStore.getState();
      if (!sheetId || !replicaId) {
        console.warn('[Cell] Ignoring edit before sheet session is initialized.');
        return;
      }
      setDraftEdit(cellId, cellValue?.value || "");
      e.preventDefault();
    } else if (e.key === 'ArrowUp') {
      moveFocus(-1, 0);
      e.preventDefault();
    } else if (e.key === 'ArrowDown') {
      moveFocus(1, 0);
      e.preventDefault();
    } else if (e.key === 'ArrowLeft') {
      moveFocus(0, -1);
      e.preventDefault();
    } else if (e.key === 'ArrowRight' || e.key === 'Tab') {
      moveFocus(0, 1);
      e.preventDefault();
    }
  };

  const moveFocus = (rowDelta: number, colDelta: number) => {
    const { rows, cols } = useSheetStore.getState();
    const rIndex = rows.findIndex(r => r.id === rowId);
    const cIndex = cols.findIndex(c => c.id === colId);
    
    if (rIndex === -1 || cIndex === -1) return;

    let nextRIndex = rIndex + rowDelta;
    let nextCIndex = cIndex + colDelta;
    
    // clamp
    nextRIndex = Math.max(0, Math.min(rows.length - 1, nextRIndex));
    nextCIndex = Math.max(0, Math.min(cols.length - 1, nextCIndex));

    const targetCellId = `${rows[nextRIndex].id}:${cols[nextCIndex].id}`;
    setFocusedCell(targetCellId);
  };

  return (
    <div
      ref={cellRef}
      tabIndex={isFocused ? 0 : -1}
      data-cell-id={cellId}
      onClick={() => setFocusedCell(cellId)}
      onDoubleClick={handleDoubleClick}
      onKeyDown={handleKeyDown}
      style={{
        position: 'relative',
        ...style,
        border: '1px solid #ddd',
        boxSizing: 'border-box',
        padding: '2px',
        backgroundColor: isOptimistic ? '#ffffe0' : '#fff',
        color: '#111827',
        outline: isFocused && !isEditing
          ? '2px solid #1a73e8'
          : primaryRemote
            ? `2px solid ${primaryRemote.color}`
            : 'none',
        outlineOffset: primaryRemote && !isFocused ? '-2px' : undefined,
        overflow: 'hidden',
        whiteSpace: 'nowrap',
        textOverflow: 'ellipsis'
      }}
    >
      {primaryRemote && !isEditing && (
        <span
          data-testid={`remote-cursor-${cellId}`}
          title={`Collaborator ${primaryRemote.userId}`}
          style={{
            position: 'absolute',
            top: 0,
            right: 0,
            backgroundColor: primaryRemote.color,
            color: '#fff',
            fontSize: '9px',
            lineHeight: '11px',
            padding: '0 3px',
            borderBottomLeftRadius: '3px',
            pointerEvents: 'none',
            zIndex: 2,
          }}
        >
          {primaryRemote.userId.slice(0, 4)}
        </span>
      )}
      {isEditing ? (
        <input
          ref={inputRef}
          type="text"
          value={draftEdit}
          onChange={(e) => setDraftEdit(cellId, e.target.value)}
          style={{
            width: '100%',
            height: '100%',
            border: 'none',
            outline: 'none',
            boxSizing: 'border-box',
            backgroundColor: '#fff',
            color: '#111827',
            fontFamily: 'inherit',
            fontSize: 'inherit'
          }}
          onBlur={() => {
            // Note: Don't cancel edit on blur automatically, because scrolling unmounts and causes blur.
            // Wait, if we blur by clicking somewhere else, we might want to commit, but for virtualization,
            // we let the user explicitly press Enter or Escape. Or we can check if it's unmounting.
          }}
        />
      ) : (
        <span>{cellValue?.value || ""}</span>
      )}
    </div>
  );
};
