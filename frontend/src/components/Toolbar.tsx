import React from 'react';
import { useSheetStore } from '../store/useSheetStore';

interface PlaceholderAction {
  id: string;
  label: string;
  title: string;
  textStyle?: React.CSSProperties;
}

/**
 * UI-2 Toolbar Shell:
 * - LEFT / FORMATTING BUTTONS: ALL formatting and undo/redo buttons in `PLACEHOLDER_GROUPS`
 *   are UI-only placeholders (explicit no-ops) until cell-level formatting metadata is
 *   modeled in the backend in a later phase. None mutate cells or emit CRDT ops.
 * - RIGHT BUTTON ("View History" / "Exit History"): REAL functional control wired directly
 *   to `useSheetStore.historyMode` / `setHistoryMode` (relocated out of the grid overlay so it
 *   never floats over sticky column/row headers).
 */
const PLACEHOLDER_GROUPS: PlaceholderAction[][] = [
  [
    // Placeholder (no-op): client undo/redo not implemented
    { id: 'undo', label: '↶', title: 'Undo (placeholder — not yet wired)' },
    // Placeholder (no-op): client redo not implemented
    { id: 'redo', label: '↷', title: 'Redo (placeholder — not yet wired)' },
  ],
  [
    // Placeholder (no-op): formatting data model does not exist yet
    { id: 'bold', label: 'B', title: 'Bold (placeholder — formatting not persisted yet)', textStyle: { fontWeight: 700 } },
    { id: 'italic', label: 'I', title: 'Italic (placeholder — formatting not persisted yet)', textStyle: { fontStyle: 'italic', fontFamily: 'Georgia, serif' } },
    { id: 'underline', label: 'U', title: 'Underline (placeholder — formatting not persisted yet)', textStyle: { textDecoration: 'underline' } },
    { id: 'strike', label: 'S', title: 'Strikethrough (placeholder — formatting not persisted yet)', textStyle: { textDecoration: 'line-through' } },
  ],
  [
    // Placeholder (no-op): alignment metadata not implemented yet
    { id: 'align-left', label: '≡L', title: 'Align left (placeholder — not yet wired)' },
    { id: 'align-center', label: '≡C', title: 'Align center (placeholder — not yet wired)' },
    { id: 'align-right', label: '≡R', title: 'Align right (placeholder — not yet wired)' },
  ],
  [
    // Placeholder (no-op): number/currency formatting not implemented yet
    { id: 'currency', label: '$', title: 'Currency format (placeholder — not yet wired)' },
    { id: 'percent', label: '%', title: 'Percent format (placeholder — not yet wired)' },
  ],
];

const NO_OP = () => {
  // Intentionally a no-op: UI-2 formatting toolbar buttons are visual placeholders only.
};

export const Toolbar: React.FC = () => {
  const historyMode = useSheetStore((state) => state.historyMode);
  const setHistoryMode = useSheetStore((state) => state.setHistoryMode);

  return (
    <div
      role="toolbar"
      aria-label="Spreadsheet toolbar"
      data-testid="spreadsheet-toolbar"
      style={{
        display: 'flex',
        alignItems: 'center',
        gap: '6px',
        padding: '4px 12px',
        backgroundColor: '#f8fafc',
        borderBottom: '1px solid #e2e8f0',
        flexShrink: 0,
        minHeight: '34px',
        boxSizing: 'border-box',
      }}
    >
      {PLACEHOLDER_GROUPS.map((group, groupIndex) => (
        <React.Fragment key={groupIndex}>
          {groupIndex > 0 && (
            <span
              aria-hidden="true"
              style={{
                width: '1px',
                height: '18px',
                backgroundColor: '#cbd5e1',
                marginInline: '2px',
              }}
            />
          )}
          <div style={{ display: 'inline-flex', alignItems: 'center', gap: '2px' }}>
            {group.map((action) => (
              <button
                key={action.id}
                type="button"
                title={action.title}
                aria-disabled="true"
                onClick={NO_OP}
                style={{
                  minWidth: '28px',
                  height: '24px',
                  padding: '0 6px',
                  border: '1px solid transparent',
                  borderRadius: '4px',
                  backgroundColor: 'transparent',
                  color: '#475569',
                  fontSize: '12px',
                  lineHeight: '22px',
                  cursor: 'default',
                  ...action.textStyle,
                }}
              >
                {action.label}
              </button>
            ))}
          </div>
        </React.Fragment>
      ))}

      {/* REAL wired control: toggles point-in-time HistoryPanel scrubber */}
      <button
        type="button"
        data-testid="view-history-btn"
        onClick={() => setHistoryMode(!historyMode)}
        style={{
          marginLeft: 'auto',
          height: '24px',
          padding: '0 10px',
          border: '1px solid #334155',
          borderRadius: '4px',
          backgroundColor: historyMode ? '#dbeafe' : '#1e293b',
          color: historyMode ? '#1d4ed8' : '#ffffff',
          fontSize: '12px',
          fontWeight: 600,
          lineHeight: '22px',
          cursor: 'pointer',
          whiteSpace: 'nowrap',
        }}
      >
        {historyMode ? 'Exit History' : 'View History'}
      </button>
    </div>
  );
};
