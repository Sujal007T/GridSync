import { describe, it, expect, beforeEach, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import React from 'react';
import { createCursorThrottler, CURSOR_THROTTLE_MS, type PresenceEvent } from '../presence';
import { useSheetStore } from '../../store/useSheetStore';
import { PresenceBar } from '../../components/PresenceBar';

vi.mock('../../api/stompClient', () => ({
  stompClient: {
    sendOp: vi.fn(),
    sendPresenceCursor: vi.fn(),
    updateLastSeenSeq: vi.fn(),
  },
}));

describe('presence channel behavior', () => {
  beforeEach(() => {
    useSheetStore.setState({
      sheetId: 'sheet-1',
      replicaId: 'user-self-1111',
      cells: {},
      presenceUsers: {},
      presenceByCell: {},
    });
    vi.clearAllMocks();
  });

  it('throttles rapid cursor-position broadcasts client-side instead of sending once per raw event', () => {
    vi.useFakeTimers();
    let now = 1_000;
    const sent: Array<{ rowId: string | null; colId: string | null }> = [];
    const throttler = createCursorThrottler(
      (rowId, colId) => sent.push({ rowId, colId }),
      CURSOR_THROTTLE_MS,
      () => now
    );

    // Rapid burst of 50 cursor moves within 25ms (0.5ms apart)
    for (let i = 0; i < 50; i++) {
      now = 1_000 + Math.floor(i * 0.5);
      throttler.schedule(`row-${i}`, `col-${i}`);
    }

    // Leading edge fires immediately once for event 0
    expect(sent).toHaveLength(1);
    expect(sent[0]).toEqual({ rowId: 'row-0', colId: 'col-0' });

    // Advance past the 100ms throttle window -> trailing edge flushes only the latest resting cursor
    now = 1_150;
    vi.advanceTimersByTime(CURSOR_THROTTLE_MS);
    expect(sent).toHaveLength(2);
    expect(sent[1]).toEqual({ rowId: 'row-49', colId: 'col-49' });

    throttler.cancel();
    vi.useRealTimers();
  });

  it('tracks two clients presence, removes on LEAVE, and expires stale entries after TTL window', () => {
    const store = useSheetStore.getState();

    const selfJoin: PresenceEvent = {
      sheetId: 'sheet-1',
      userId: 'user-self-1111',
      type: 'JOIN',
      rowId: null,
      colId: null,
      color: '#1a73e8',
      timestamp: 1000,
      ttlSeconds: 30,
    };

    const peerCursor: PresenceEvent = {
      sheetId: 'sheet-1',
      userId: 'user-peer-2222',
      type: 'CURSOR',
      rowId: 'r1',
      colId: 'c1',
      color: '#e65100',
      timestamp: 1000,
      ttlSeconds: 5,
    };

    store.applyPresenceEvent(selfJoin, 10_000);
    store.applyPresenceEvent(peerCursor, 10_000);

    let state = useSheetStore.getState();
    expect(Object.keys(state.presenceUsers)).toHaveLength(2);
    expect(state.presenceByCell['r1:c1']).toHaveLength(1);
    expect(state.presenceByCell['r1:c1'][0].userId).toBe('user-peer-2222');
    // Isolated from durable cell state
    expect(Object.keys(state.cells)).toHaveLength(0);

    // Peer heartbeat preserves cursor position and refreshes TTL
    store.applyPresenceEvent(
      {
        sheetId: 'sheet-1',
        userId: 'user-peer-2222',
        type: 'HEARTBEAT',
        rowId: null,
        colId: null,
        color: '#e65100',
        timestamp: 12_000,
        ttlSeconds: 5,
      },
      12_000
    );
    state = useSheetStore.getState();
    expect(state.presenceUsers['user-peer-2222'].rowId).toBe('r1');

    // Prune before peer TTL expires (5s from 12_000 -> 17_000) keeps peer
    store.pruneExpiredPresence(16_000);
    expect(useSheetStore.getState().presenceUsers['user-peer-2222']).toBeDefined();

    // Prune after peer TTL expires removes peer while keeping self (30s TTL)
    store.pruneExpiredPresence(18_000);
    state = useSheetStore.getState();
    expect(state.presenceUsers['user-peer-2222']).toBeUndefined();
    expect(state.presenceByCell['r1:c1']).toBeUndefined();
    expect(state.presenceUsers['user-self-1111']).toBeDefined();

    // Explicit LEAVE removes remaining user cleanly
    store.applyPresenceEvent(
      {
        sheetId: 'sheet-1',
        userId: 'user-self-1111',
        type: 'LEAVE',
        rowId: null,
        colId: null,
        color: '#1a73e8',
        timestamp: 19_000,
        ttlSeconds: 30,
      },
      19_000
    );
    expect(Object.keys(useSheetStore.getState().presenceUsers)).toHaveLength(0);
  });

  it('renders active collaborators and self badge in PresenceBar', () => {
    const store = useSheetStore.getState();
    store.applyPresenceEvent({
      sheetId: 'sheet-1',
      userId: 'user-self-1111',
      type: 'JOIN',
      rowId: null,
      colId: null,
      color: '#1a73e8',
      timestamp: 1000,
      ttlSeconds: 30,
    });
    store.applyPresenceEvent({
      sheetId: 'sheet-1',
      userId: 'user-peer-2222',
      type: 'JOIN',
      rowId: 'r1',
      colId: 'c2',
      color: '#e65100',
      timestamp: 1000,
      ttlSeconds: 30,
    });

    render(React.createElement(PresenceBar));
    expect(screen.getByTestId('presence-bar').textContent).toContain('Online (2):');
    expect(screen.getByTestId('presence-badge-user-self-1111').textContent).toContain('user-s (you)');
    expect(screen.getByTestId('presence-badge-user-peer-2222').textContent).toContain('user-p');
  });
});
