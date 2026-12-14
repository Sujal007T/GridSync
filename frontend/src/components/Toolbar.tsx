import React from 'react';
import { useSheetStore } from '../store/useSheetStore';

interface PlaceholderAction {
  id: string;
  title: string;
  icon: React.ReactNode;
}

const iconProps = {
  width: 15,
  height: 15,
  viewBox: '0 0 24 24',
  fill: 'none',
  stroke: 'currentColor',
  strokeWidth: 2,
  strokeLinecap: 'round' as const,
  strokeLinejoin: 'round' as const,
  'aria-hidden': true,
};

/**
 * UI-2 / UI-3 Toolbar Shell:
 * - LEFT / FORMATTING BUTTONS: ALL formatting and undo/redo buttons in `PLACEHOLDER_GROUPS`
 *   are UI-only placeholders (explicit no-ops) until cell-level formatting metadata is
 *   modeled in the backend in a later phase. None mutate cells or emit CRDT ops.
 * - RIGHT BUTTON ("View History" / "Exit History"): REAL functional control wired directly
 *   to `useSheetStore.historyMode` / `setHistoryMode`.
 */
const PLACEHOLDER_GROUPS: PlaceholderAction[][] = [
  [
    // Placeholder (no-op): client undo/redo not implemented
    {
      id: 'undo',
      title: 'Undo (placeholder — not yet wired)',
      icon: (
        <svg {...iconProps}>
          <path d="M9 14 4 9l5-5" />
          <path d="M4 9h10.5a5.5 5.5 0 0 1 5.5 5.5a5.5 5.5 0 0 1-5.5 5.5H11" />
        </svg>
      ),
    },
    // Placeholder (no-op): client redo not implemented
    {
      id: 'redo',
      title: 'Redo (placeholder — not yet wired)',
      icon: (
        <svg {...iconProps}>
          <path d="m15 14 5-5-5-5" />
          <path d="M20 9H9.5A5.5 5.5 0 0 0 4 14.5A5.5 5.5 0 0 0 9.5 20H13" />
        </svg>
      ),
    },
  ],
  [
    // Placeholder (no-op): formatting data model does not exist yet
    {
      id: 'bold',
      title: 'Bold (placeholder — formatting not persisted yet)',
      icon: (
        <svg {...iconProps} strokeWidth={2.3}>
          <path d="M6 4h8a4 4 0 0 1 0 8H6z" />
          <path d="M6 12h9a4 4 0 0 1 0 8H6z" />
        </svg>
      ),
    },
    {
      id: 'italic',
      title: 'Italic (placeholder — formatting not persisted yet)',
      icon: (
        <svg {...iconProps}>
          <line x1="19" y1="4" x2="10" y2="4" />
          <line x1="14" y1="20" x2="5" y2="20" />
          <line x1="15" y1="4" x2="9" y2="20" />
        </svg>
      ),
    },
    {
      id: 'underline',
      title: 'Underline (placeholder — formatting not persisted yet)',
      icon: (
        <svg {...iconProps}>
          <path d="M6 4v6a6 6 0 0 0 12 0V4" />
          <line x1="4" y1="20" x2="20" y2="20" />
        </svg>
      ),
    },
    {
      id: 'strike',
      title: 'Strikethrough (placeholder — formatting not persisted yet)',
      icon: (
        <svg {...iconProps}>
          <path d="M16 4H9a3 3 0 0 0-2.83 4" />
          <path d="M14 12a4 4 0 0 1 0 8H6" />
          <line x1="4" y1="12" x2="20" y2="12" />
        </svg>
      ),
    },
  ],
  [
    // Placeholder (no-op): alignment metadata not implemented yet
    {
      id: 'align-left',
      title: 'Align left (placeholder — not yet wired)',
      icon: (
        <svg {...iconProps}>
          <line x1="21" y1="6" x2="3" y2="6" />
          <line x1="15" y1="12" x2="3" y2="12" />
          <line x1="17" y1="18" x2="3" y2="18" />
        </svg>
      ),
    },
    {
      id: 'align-center',
      title: 'Align center (placeholder — not yet wired)',
      icon: (
        <svg {...iconProps}>
          <line x1="21" y1="6" x2="3" y2="6" />
          <line x1="17" y1="12" x2="7" y2="12" />
          <line x1="19" y1="18" x2="5" y2="18" />
        </svg>
      ),
    },
    {
      id: 'align-right',
      title: 'Align right (placeholder — not yet wired)',
      icon: (
        <svg {...iconProps}>
          <line x1="21" y1="6" x2="3" y2="6" />
          <line x1="21" y1="12" x2="9" y2="12" />
          <line x1="21" y1="18" x2="7" y2="18" />
        </svg>
      ),
    },
  ],
  [
    // Placeholder (no-op): number/currency formatting not implemented yet
    {
      id: 'currency',
      title: 'Currency format (placeholder — not yet wired)',
      icon: (
        <svg {...iconProps}>
          <line x1="12" y1="2" x2="12" y2="22" />
          <path d="M17 5H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6" />
        </svg>
      ),
    },
    {
      id: 'percent',
      title: 'Percent format (placeholder — not yet wired)',
      icon: (
        <svg {...iconProps}>
          <line x1="19" y1="5" x2="5" y2="19" />
          <circle cx="6.5" cy="6.5" r="2.5" />
          <circle cx="17.5" cy="17.5" r="2.5" />
        </svg>
      ),
    },
  ],
];

const NO_OP = () => {
  // Intentionally a no-op: UI-2/UI-3 formatting toolbar buttons are visual placeholders only.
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
        gap: '4px',
        padding: '4px 12px',
        backgroundColor: '#f0f4f9',
        borderBottom: '1px solid #dadce0',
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
                backgroundColor: '#dadce0',
                marginInline: '4px',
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
                  display: 'inline-flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  width: '26px',
                  height: '24px',
                  padding: 0,
                  border: '1px solid transparent',
                  borderRadius: '4px',
                  backgroundColor: 'transparent',
                  color: '#444746',
                  cursor: 'default',
                }}
              >
                {action.icon}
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
          border: historyMode ? '1px solid #1a73e8' : '1px solid #dadce0',
          borderRadius: '4px',
          backgroundColor: historyMode ? '#e8f0fe' : '#ffffff',
          color: historyMode ? '#1967d2' : '#1f2937',
          fontSize: '12px',
          fontWeight: 500,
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
