import { describe, it, expect } from 'vitest';
import conformanceFixture from '../../../../test-fixtures/crdt-conformance.json';
import { merge } from '../CrdtMerger';
import type { CellValue } from '../CellValue';
import { HybridLogicalClock } from '../HybridLogicalClock';

/**
 * Convergence and cross-language conformance tests for CELL_SET operations.
 * Structural row/col ops remain frontend-only at Phase 9/10 and are explicitly out of scope.
 */

interface CellOp {
  cellId: string;
  cellValue: CellValue;
}

interface FixtureCell {
  value: string;
  hlc: { physicalTime: number; logicalCounter: number; replicaId: string };
  replicaId: string;
}

interface ConformanceCase {
  name: string;
  a: FixtureCell;
  b: FixtureCell;
  expectedCompare: number;
  expectedWinner: 'a' | 'b';
}

const REPLICA_POOL = [
  '00000000-0000-0000-0000-00000000000a',
  '11111111-1111-1111-1111-111111111111',
  '7fffffff-ffff-ffff-ffff-ffffffffffff',
  '80000000-0000-0000-0000-000000000000',
  'AbCdEf12-3456-7890-aBcD-ef1234567890',
  'FFFFFFFF-FFFF-FFFF-FFFF-FFFFFFFFFFFF',
];

function mulberry32(seed: number): () => number {
  let t = seed >>> 0;
  return () => {
    t += 0x6d2b79f5;
    let r = Math.imul(t ^ (t >>> 15), t | 1);
    r ^= r + Math.imul(r ^ (r >>> 7), r | 61);
    return ((r ^ (r >>> 14)) >>> 0) / 4294967296;
  };
}

function shuffleWithSeed<T>(items: T[], seed: number): T[] {
  const rng = mulberry32(seed);
  const copy = [...items];
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(rng() * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}

function generateRandomCellOps(count: number, seed: number): CellOp[] {
  const rng = mulberry32(seed);
  const cellIds = Array.from({ length: 20 }, (_, i) => `row-${Math.floor(i / 4)}:col-${i % 4}`);
  const baseTime = 1_700_000_000_000;
  const ops: CellOp[] = [];
  const perReplicaClockCounters = new Map<string, number>();

  for (let i = 0; i < count; i++) {
    const cellId = cellIds[Math.floor(rng() * cellIds.length)];
    // Narrow physicalTime bucket forces frequent same-HLC tiebreaks across different replicas,
    // while monotonic per-(replicaId, physicalTime) logicalCounter preserves HLC uniqueness within a replica.
    const physicalTime = baseTime + Math.floor(rng() * 8);
    const replicaId = REPLICA_POOL[Math.floor(rng() * REPLICA_POOL.length)];
    const clockKey = `${replicaId.toLowerCase()}:${physicalTime}`;
    const logicalCounter = perReplicaClockCounters.get(clockKey) ?? 0;
    perReplicaClockCounters.set(clockKey, logicalCounter + 1);
    const value = `v-${seed}-${i}-${Math.floor(rng() * 10_000)}`;

    const hlc = new HybridLogicalClock(physicalTime, logicalCounter, replicaId);
    ops.push({ cellId, cellValue: { value, hlc, replicaId } });
  }
  return ops;
}

function applyOps(state: Record<string, CellValue>, ops: CellOp[]): void {
  for (const op of ops) {
    const existing = state[op.cellId];
    state[op.cellId] = existing ? merge(existing, op.cellValue) : op.cellValue;
  }
}

function serializeState(state: Record<string, CellValue>): string {
  const entries = Object.keys(state)
    .sort()
    .map((k) => {
      const cv = state[k];
      return [
        k,
        `${cv.value}@${cv.hlc.physicalTime}:${cv.hlc.logicalCounter}:${cv.replicaId.toLowerCase()}`,
      ];
    });
  return JSON.stringify(entries);
}

describe('CRDT Convergence & Cross-Language Conformance', () => {
  it('converges across multiple random seeds and shuffled application orders (with duplicates)', () => {
    for (let seed = 1; seed <= 15; seed++) {
      const ops = generateRandomCellOps(200, seed);

      const replicaA: Record<string, CellValue> = {};
      const replicaB: Record<string, CellValue> = {};
      const replicaC: Record<string, CellValue> = {};

      applyOps(replicaA, ops);

      const shuffled = shuffleWithSeed(ops, seed * 97 + 13);
      applyOps(replicaB, shuffled);

      const withDuplicates = shuffleWithSeed([...shuffled, ...ops.slice(0, 50)], seed * 193 + 5);
      applyOps(replicaC, withDuplicates);

      expect(serializeState(replicaB)).toBe(serializeState(replicaA));
      expect(serializeState(replicaC)).toBe(serializeState(replicaA));
    }
  });

  it('converges when an offline replica applies catch-up ops late and out-of-band', () => {
    for (let seed = 101; seed <= 110; seed++) {
      const allOps = generateRandomCellOps(180, seed);
      const initialShared = allOps.slice(0, 40);
      const remoteOnlineOps = allOps.slice(40, 120);
      const localOfflineOps = allOps.slice(120, 180);

      const onlineReplica: Record<string, CellValue> = {};
      const offlineReplica: Record<string, CellValue> = {};

      // 1. Both replicas start from shared baseline
      applyOps(onlineReplica, initialShared);
      applyOps(offlineReplica, initialShared);

      // 2. Disconnect: offlineReplica queues/applies local edits while onlineReplica receives remote edits
      applyOps(offlineReplica, localOfflineOps);
      applyOps(onlineReplica, remoteOnlineOps);

      // 3. Reconnect: offlineReplica receives missed remote ops late (+ lost-ack overlap); onlineReplica receives flushed offline queue
      const lateCatchUp = shuffleWithSeed(
        [...remoteOnlineOps, ...localOfflineOps.slice(0, 15)],
        seed * 41 + 3
      );
      applyOps(offlineReplica, lateCatchUp);

      const replayedOfflineQueue = shuffleWithSeed(localOfflineOps, seed * 59 + 7);
      applyOps(onlineReplica, replayedOfflineQueue);

      expect(serializeState(offlineReplica)).toBe(serializeState(onlineReplica));
    }
  });

  it('matches the shared cross-language crdt-conformance.json fixture (including UUID case normalization)', () => {
    const fixture = conformanceFixture as { cases: ConformanceCase[] };
    expect(fixture.cases.length).toBeGreaterThanOrEqual(10);

    for (const c of fixture.cases) {
      const hlcA = new HybridLogicalClock(c.a.hlc.physicalTime, c.a.hlc.logicalCounter, c.a.hlc.replicaId);
      const hlcB = new HybridLogicalClock(c.b.hlc.physicalTime, c.b.hlc.logicalCounter, c.b.hlc.replicaId);
      const valA: CellValue = { value: c.a.value, hlc: hlcA, replicaId: c.a.replicaId };
      const valB: CellValue = { value: c.b.value, hlc: hlcB, replicaId: c.b.replicaId };

      expect(hlcA.compareTo(hlcB), `HLC compareTo failed on case ${c.name}`).toBe(c.expectedCompare);

      const expected = c.expectedWinner === 'a' ? valA : valB;
      const merged = merge(valA, valB);
      expect(merged, `merge() failed on case ${c.name}`).toBe(expected);
    }
  });
});
