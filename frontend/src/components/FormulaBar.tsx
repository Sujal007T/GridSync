import React, { useMemo } from 'react';
import { useSheetStore } from '../store/useSheetStore';
import { commitCellDraft } from '../utils/cellCommit';
import { formatCellReference } from '../utils/gridLayout';

/**
 * Formula bar displaying the active cell's A1 reference and value derived from
 * `useSheetStore.focusedCellId`. Edits flow directly into `draftEdits[cellId]`
 * and commit via the shared `commitCellDraft` path used by `Cell.tsx`.
 */
export const FormulaBar: React.FC = () => {
  const focusedCellId = useSheetStore((state) => state.focusedCellId);
  const rows = useSheetStore((state) => state.rows);
  const cols = useSheetStore((state) => state.cols);
  const historyMode = useSheetStore((state) => state.historyMode);

  const cellValue = useSheetStore((state) => {
    if (!focusedCellId) return undefined;
    return state.historyMode ? state.historyCells[focusedCellId] : state.cells[focusedCellId];
  });
  const draftValue = useSheetStore((state) =>
    focusedCellId ? state.draftEdits[focusedCellId] : undefined
  );
  const setDraftEdit = useSheetStore((state) => state.setDraftEdit);
  const cancelEdit = useSheetStore((state) => state.cancelEdit);

  const cellReference = useMemo(() => {
    if (!focusedCellId) return '';
    const [rowId, colId] = focusedCellId.split(':');
    const rIndex = rows.findIndex((r) => r.id === rowId);
    const cIndex = cols.findIndex((c) => c.id === colId);
    return formatCellReference(rIndex, cIndex);
  }, [focusedCellId, rows, cols]);

  const inputValue = focusedCellId
    ? draftValue !== undefined
      ? draftValue
      : (cellValue?.value ?? '')
    : '';

  const isDisabled = !focusedCellId || historyMode;

  const handleKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (!focusedCellId || historyMode) return;
    if (e.key === 'Enter') {
      e.preventDefault();
      if (draftValue !== undefined) {
        commitCellDraft(focusedCellId);
      }
      e.currentTarget.blur();
    } else if (e.key === 'Escape') {
      e.preventDefault();
      cancelEdit(focusedCellId);
      e.currentTarget.blur();
    }
  };

  return (
    <div
      data-testid="formula-bar"
      data-formula-bar="true"
      style={{
        display: 'flex',
        alignItems: 'center',
        height: '32px',
        padding: '0 10px',
        gap: '8px',
        backgroundColor: '#ffffff',
        borderBottom: '1px solid #cbd5e1',
        flexShrink: 0,
        boxSizing: 'border-box',
      }}
    >
      <div
        data-testid="formula-cell-ref"
        aria-label="Selected cell reference"
        style={{
          minWidth: '64px',
          height: '22px',
          lineHeight: '22px',
          padding: '0 8px',
          border: '1px solid #d1d5db',
          borderRadius: '4px',
          backgroundColor: '#f8fafc',
          color: '#111827',
          fontSize: '12px',
          fontWeight: 600,
          textAlign: 'center',
          boxSizing: 'border-box',
        }}
      >
        {cellReference || '—'}
      </div>

      <span
        aria-hidden="true"
        style={{
          color: '#64748b',
          fontStyle: 'italic',
          fontFamily: 'Georgia, serif',
          fontSize: '13px',
          fontWeight: 600,
          userSelect: 'none',
        }}
      >
        fx
      </span>

      <input
        data-testid="formula-bar-input"
        data-formula-bar="true"
        type="text"
        aria-label="Formula bar value"
        disabled={isDisabled}
        placeholder={focusedCellId ? 'Enter value' : 'Select a cell'}
        value={inputValue}
        onChange={(e) => {
          if (!focusedCellId || historyMode) return;
          setDraftEdit(focusedCellId, e.target.value);
        }}
        onKeyDown={handleKeyDown}
        style={{
          flexGrow: 1,
          height: '24px',
          padding: '0 8px',
          border: '1px solid #d1d5db',
          borderRadius: '4px',
          backgroundColor: isDisabled ? '#f8fafc' : '#ffffff',
          color: '#111827',
          fontSize: '13px',
          outline: 'none',
          boxSizing: 'border-box',
        }}
      />
    </div>
  );
};
