export type PresenceType = 'JOIN' | 'HEARTBEAT' | 'CURSOR' | 'LEAVE';

export interface PresenceEvent {
  sheetId: string;
  userId: string;
  type: PresenceType;
  rowId: string | null;
  colId: string | null;
  color: string;
  timestamp: number;
  ttlSeconds: number;
}

export interface PresenceUpdate {
  type: PresenceType;
  rowId: string | null;
  colId: string | null;
}

export const CURSOR_THROTTLE_MS = 100;
export const PRESENCE_HEARTBEAT_MS = 10_000;
export const PRESENCE_SWEEP_MS = 2_000;

export interface CursorThrottler {
  schedule: (rowId: string | null, colId: string | null) => void;
  cancel: () => void;
}

/**
 * Leading + trailing edge throttle for cursor-position broadcasts.
 * Prevents flooding the presence pub/sub channel on rapid keyboard navigation or pointer movement
 * while guaranteeing the final resting cell is always delivered.
 */
export function createCursorThrottler(
  sendFn: (rowId: string | null, colId: string | null) => void,
  intervalMs: number = CURSOR_THROTTLE_MS,
  nowFn: () => number = () => Date.now()
): CursorThrottler {
  let lastSentAt = -Infinity;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let pending: { rowId: string | null; colId: string | null } | null = null;

  const schedule = (rowId: string | null, colId: string | null) => {
    const now = nowFn();
    const elapsed = now - lastSentAt;

    if (elapsed >= intervalMs && timer === null) {
      lastSentAt = now;
      pending = null;
      sendFn(rowId, colId);
      return;
    }

    pending = { rowId, colId };
    if (timer === null) {
      const remaining = Math.max(0, intervalMs - elapsed);
      timer = setTimeout(() => {
        timer = null;
        if (pending) {
          const next = pending;
          pending = null;
          lastSentAt = nowFn();
          sendFn(next.rowId, next.colId);
        }
      }, remaining);
    }
  };

  const cancel = () => {
    if (timer !== null) {
      clearTimeout(timer);
      timer = null;
    }
    pending = null;
  };

  return { schedule, cancel };
}

export async function fetchActivePresence(sheetId: string, token: string): Promise<PresenceEvent[]> {
  try {
    const res = await fetch(`/api/sheets/${sheetId}/presence`, {
      headers: { Authorization: `Bearer ${token}` }
    });
    if (!res.ok) return [];
    return await res.json();
  } catch {
    return [];
  }
}
