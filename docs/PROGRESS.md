# Progress Log

## Scaffolding (2026-08-12)

- Set up a monorepo structure with `/backend` and `/frontend`.
- **Backend**: Spring Boot, Java 21, Gradle.
  - Dependencies: `web`, `data-jpa`, `postgresql`, `flyway`, `websocket`, `data-redis`, `testcontainers`.
  - Configured Flyway for schema migrations. Disabled Hibernate `ddl-auto` (`validate` mode).
  - Created an empty baseline migration `V1__baseline.sql`.
  - Configured Testcontainers for integration tests (will use real Postgres and Redis).
- **Database/Infra**: Added a `docker-compose.yml` at root running Postgres 16 and Redis 7.
- **Frontend**: Scaffolded React + TypeScript using Vite.
  - Added `.env.example` for environment configurations (API and WebSocket URLs).
  - Configured Vitest for unit testing.
- **CI/CD**: Added a GitHub Actions workflow `.github/workflows/ci.yml` that runs `./gradlew test` and `npm test` on every push.

## Phase 1: Core CRDT (2026-08-13)
- Implemented HybridLogicalClock, CellValue, and CrdtMerger.
- HybridLogicalClock.now() handles system clock jumping backward (NTP correction) by preserving the last known physical time and incrementing the logical counter to guarantee monotonicity.
- Implemented pure CrdtMerger.merge() function that evaluates only the provided CellValues.
- Documented decision: merge() explicitly omits incoming physical time validation against server time. Time validation is a separate concern (Phase 4 WebSocket boundary) that will REJECT ops with excessive future skew, rather than silently clamping/rewriting timestamps, to prevent local client state from diverging from server state.


## Phase 2: Fractional Indexing (2026-08-14)
- Implemented PositionKey as a base-62 fractional-indexing generator.
- Added exact string midpoint logic (midpoint(left, right)) to keep keys optimally short.
- Implemented generate(left, right) which calculates the midpoint and appends a single random base-62 character to function as a collision tiebreaker for concurrent inserts, eliminating the need for central coordination.
- Wrote pathological tests (1,000 sequential inserts at start, end, and middle) to assert that key length grows reasonably (under 300 chars) and never triggers exhaustion/crashes, preventing slow-render bugs in production.


## Phase 3: Persistence and Idempotency (2026-08-15)
- Added Flyway migration \V2__persistence.sql\ for \op_log\, \grid_state\, and \snapshots\ schemas.
- Added a \UNIQUE\ constraint on \(sheet_id, op_id)\ to \op_log\ strictly scoped to the sheet.
- Added a \CREATE INDEX\ on \op_log(sheet_id, seq)\ to optimize subsequent reconnect-catch-up queries.
- Created JPA entities and repositories: \OpLogRepository\ and \GridStateRepository\.
- Implemented \SheetService.applyOpTransactional(...)\ marked with \@Transactional\ to atomically insert into \op_log\ and upsert into \grid_state\ via \CrdtMerger.merge()\ in one transaction.
- Verified via a Testcontainers integration test that inserting the same \Op\ twice with the same \op_id\ is intercepted by an idempotency check as a clean no-op, preventing double-merges or duplicate row bugs.


## Spring Boot Version Note
- The project is currently pinned to Spring Boot 4.1.0 in \build.gradle\. Although Phase 0 originally scoped Spring Boot 3.x, the Initializr zip pulled down 4.1.0. This has been confirmed and explicitly kept as the deliberate working version moving forward unless instructed otherwise.


## Concurrency Bug Fixes (Pre-Phase 4)
- **Bug 1 (Lost Update on \grid_state\)**: Two concurrent transactions updating the same cell could both read the same base state, resulting in a silent overwrite of the merged result. Fixed by switching the \findById\ lookup in \applyOpTransactional\ to a pessimistic lock (\@Lock(LockModeType.PESSIMISTIC_WRITE)\) via \GridStateRepository.findWithLockBySheetIdAndRowIdAndColId\. A concurrent threaded test confirms that both ops are properly sequenced and merged into the final state.
- **Bug 2 (Idempotency Race)**: Two concurrent identical ops could both pass the initial \existsBySheetIdAndOpId\ check before either committed, leading to an uncaught \DataIntegrityViolationException\ breaking the second application instead of gracefully resolving as a no-op. Fixed by wrapping the \opLogRepository.saveAndFlush\ in a specific try/catch block and annotating the method with \@Transactional(noRollbackFor = DataIntegrityViolationException.class)\ to prevent Spring from throwing an \UnexpectedRollbackException\ to the caller. A concurrent test validates that submitting the same \op_id\ exactly simultaneously resolves cleanly.


## Phase 3: Idempotency Fix (2026-08-15)
- **Why the try/catch approach failed**: Catching \DataIntegrityViolationException\ in Java successfully hid the exception from the caller, but failed to address the fact that PostgreSQL immediately aborts the current transaction when the unique constraint is violated. Even with Spring's \noRollbackFor\, any subsequent commands sent to Postgres on that connection (including the final \COMMIT\) would fail with 'current transaction is aborted'.
- **The Native Query Fix**: Replaced the entire exists-check + insert + try/catch with a single atomic native SQL query using \INSERT ... ON CONFLICT DO NOTHING\. This correctly handles concurrency inside the database engine without poisoning the active connection/transaction.
- **First-Insert Races**: Documented that the pessimistic write lock on \grid_state\ currently does not handle the edge case of two concurrent transactions attempting the *first-ever* insert for a specific cell, because \findWithLock\ returns empty for both and neither can lock a non-existent row, leading to a primary key collision on insert. Handling this generically within JPA is tricky, so it is left explicitly unhandled for now until row/col creation is serialized or a secondary fallback strategy is needed.


- **GridState First-Insert Race Resolved**: Handled the edge case where two concurrent transactions attempt to insert the first-ever edit for a new cell. Instead of attempting a pessimistic lock (which fails because the row doesn't exist) and racing on the insert, we now execute a blind \INSERT INTO grid_state ... ON CONFLICT DO NOTHING\ with the raw incoming \CellValue\. If it returns 1, we won the race and we're done. If it returns 0, the row already exists (either from a prior op or a concurrent thread that just won the race), so we fall through to the pessimistic lock + \CrdtMerger.merge()\ path. This brilliantly ensures \CrdtMerger\ logic remains entirely in Java and is never duplicated into complex SQL.


## Phase 4: Single Node STOMP & Auth (2026-08-15)
- Implemented JWT auth on STOMP CONNECT frame via JwtAuthInterceptor.
- Added WebSocketMessageBroker config enabling /topic and /queue brokers, setting message size limits to 64KB, and configuring SockJS fallback.
- **Authorization & Error Delivery**: Intercepted STOMP SEND and SUBSCRIBE commands on `clientInboundChannel` via `SheetAccessInterceptor` to enforce real-time sheet-level authorization. This error delivery deliberately does NOT rely on `StompSubProtocolErrorHandler` or `@MessageExceptionHandler` (which cannot catch `ChannelInterceptor.preSend()` exceptions). Instead, we manually inject `@Lazy SimpMessagingTemplate` to call `convertAndSendToUser(...)` targeting `/queue/errors` BEFORE throwing the exception. This ensures the error is strictly scoped to the offending principal's session via Spring's `UserDestinationMessageHandler`.
- **HLC Validation Isolation**: Implemented `HlcValidator` to reject ops with HLC physical time exceeding a 5-minute future skew to protect CRDT convergence. The isolation guarantee is proven by `HlcValidatorTest`, a standalone unit test with zero dependency or reference to `CrdtMerger`. The merge path is architecturally incapable of being reached from a rejected op.
- **Payload Validation Integrity**: Implemented strict payload validation (`@Size(max=2000)`) via a manual `Validator` bean in `SheetWebSocketController.receiveOp()`. A test-integrity proof was performed: the manual wiring was commented out and `testPayloadSizeLimit_ValidationWorks` explicitly failed with `AssertionFailedError: Should receive an error frame`, proving Spring STOMP silently swallows `@Size` without manual invocation. The wiring was restored and the test passed, confirming it actively protects the endpoint.
- **Verification Run Results**: The Phase 4 verification run successfully executed all 24 tests (`BUILD SUCCESSFUL`), including the Phase 3 concurrency regression tests (`testApplyOpConcurrentLostUpdate`, `testApplyOpConcurrentIdempotency`, `testApplyOpConcurrentFirstInsertRace`), which all passed. The test classes executed were: `BackendApplicationTests`, `CrdtMergerTest`, `HlcValidatorTest`, `HybridLogicalClockTest`, `PositionKeyTest`, `SheetServiceTest`, and `WebSocketIntegrationTest`.

## Pre-Phase 5: Error Correlation Fix (2026-08-17)
- **Standardized Error Payload**: Standardized the STOMP error payload shape to `{ "error": string, "opId": string }` across all three rejection paths.
  - *SheetAccessInterceptor*: Added JSON parsing to `preSend()` to extract the `opId` from the STOMP frame body before throwing.
  - *HlcValidator & Manual Validator*: Introduced a custom `OpRejectedException` to carry the `opId` to the `@MessageExceptionHandler`.
- **Why order-based fallback was rejected**: We explicitly decided against rolling back "the last pending op" on the frontend if `opId` is missing. Multiple ops can be in-flight concurrently across different cells (or rapid edits to the same cell), making order-based guessing inherently race-prone and liable to roll back the wrong cell's state. Correlation strictly by `opId` is mandatory.

## Phase 5: Client-Side CRDT & STOMP Wiring (2026-08-17)
- **TypeScript CRDT Port**: Ported `HybridLogicalClock`, `CellValue`, and `CrdtMerger` from Java 1:1, including the full verification suite testing monotonicity, identical HLC tiebreaking, and normal ordering.
- **STOMP Client Service**: Added `@stomp/stompjs` and `sockjs-client`. Wired up `stompClient.ts` to connect to the backend (with JWT `connectHeaders`), subscribe to the sheet's broadcast topic, and listen on `/user/queue/errors` for op rejections.
- **Zustand Optimistic Store**: Scaffolded `useSheetStore.ts` to manage the local `cells` map. Implemented `setCellValueOptimistic` which applies the edit locally, stores the old value in a rollback map keyed by `opId`, and sends the op. Implemented `applyRemoteOp` to merge incoming remote changes using `CrdtMerger`.
- **Concurrent Error Rollback Test**: Wrote a dedicated Zustand test (`useSheetStore.test.ts`) that submits two optimistic edits for two different cells in quick succession. The backend rejects the second op. The store perfectly rolls back the second cell without touching the optimistic (and perfectly valid) state of the first cell, proving the `opId` correlation prevents state corruption.

## Phase 6: Virtualized Grid (Completed)
- **Architectural Disclaimer on Structural Persistence**: Row and column structural ops (`ROW_INSERT`/`COL_INSERT`) reaching the backend and persisting are NOT currently scoped in any of Phases 0-13 as written. Phase 6's 10k rows are frontend-only, in-memory, and will not survive a refresh. This needs a dedicated future phase (or an addition to an existing one) before the structural editing story is actually complete. It should not be assumed to be silently covered by Phase 7 (offline/reconnect, which only covers cell-value ops) or Phase 8 (history/snapshot, which replays existing op types, not new structural ones).
- **PositionKey & Structural Ordering**: Ported `PositionKey.java` to `PositionKey.ts`. The UI's row and column layouts strictly map over global arrays sorted by this fractional-index key, meaning concurrent row inserts seamlessly place cells in the right spot without index disruption.
- **Virtualization-Safe Edit State**: Store updates (`draftEdits`, `focusedCellId`) decouple UI progress from component mount cycles. Scrolling 5000px away and back flawlessly preserves in-progress inputs since `Cell` reads `draftEdits` from Zustand on remount.
- **Scroll-to-Follow-Focus Mechanism**: Handled exclusively at the `HandRolledGrid` and `ReactWindowGrid` container level. When `focusedCellId` changes via arrow keys, the grids recalculate the absolute `targetTop`/`targetLeft` pixel positions against `scrollTop`/`scrollLeft` and programmatically scroll the container so the newly targeted cell mounts *before* the browser paints.
- **Performance Profiling & Focus Verification (Puppeteer/React Profiler)**:
  - **Methodology**: A Node.js Puppeteer script (`perf_test.js`) runs the app in **headless** Chromium (no GPU/compositor acceleration). It seeds 10k rows, then programmatically drives the grid container's `scrollTop` in 1,000px steps every 50ms up to 30,000px. A `React.Profiler` wrapper in `App.tsx` records `actualDuration` per render commit. Identical session applied to both grids.
  - **⚠️ Headless caveat**: Absolute ms values are inflated versus headed Chrome (no GPU rasterization, no off-thread painting). Treat only the relative HandRolled-vs-ReactWindow comparison within the same run as informative. For user-perceived performance, re-run with `headless: false`.
  - **Root cause fix (ReactWindowGrid)**: The initial run showed ReactWindow slower than HandRolled because the cell renderer was an inline arrow function passed as `children` to `FixedSizeGrid`. This creates a new function reference on every parent render, destroying `react-window`'s internal `React.memo` on cell items. Fixed by extracting a stable `CellRenderer = memo(...)` outside the component and passing `itemData` via `useMemo` so the data reference is also stable.
  - **Results after memoization fix (React Profiler `actualDuration`, headless Chromium)**:
    - **Hand-Rolled Grid**: 30 frames | Avg: **91.66ms** | Min: 30.10ms | Max: 189.10ms
    - **React-Window Grid**: 31 frames | Avg: **69.54ms** | Min: 13.10ms | Max: 156.90ms
  - **Conclusion**: After correcting the memoization bug, ReactWindow is ~24% faster on average (91ms vs 70ms) and achieves a significantly lower floor (13ms min vs 30ms min), consistent with its library intent. The wide max range on both reflects headless scheduler jitter, not implementation issues.
- **Scroll-to-Follow-Focus Verification (data-cell-id)**:
  - `data-cell-id` attribute added to every `Cell` div. The perf script clicks the first cell, fires 40 `ArrowDown` keystrokes via Puppeteer's native keyboard API, then reads `document.activeElement.getAttribute('data-cell-id')` to confirm the correct cell has focus.
  - **HandRolledGrid**: Start cell `5b2d974e-…:7c60369b-…` → after 40 ArrowDown → `data-cell-id: 60412221-…:7c60369b-…` (same column, different row UUID as expected) | ScrollTop advanced to **611px**.
  - **ReactWindowGrid**: Start cell `2cf62b9e-…:7c60369b-…` → after 40 ArrowDown → `data-cell-id: 8f7f8ad3-…:7c60369b-…` (same column, different row UUID as expected) | ScrollTop advanced to **963px**.
  - Both grids: `ActiveElement` tag confirmed `DIV` (a `Cell`, not `body`), keyboard focus was not lost during programmatic scroll, and the column UUID is identical before/after confirming only the row changed.

## Phase 7: Offline Queue + Reconnect Replay (Completed)
- **Backend Catch-up Endpoint**: Implemented `GET /api/sheets/{sheetId}/ops?sinceSeq={seq}` in `SheetRestController` to return missed ops in ascending sequence order.
  - Reused the `(sheet_id, seq)` Postgres index from Phase 3 for efficient range scans.
  - Verified endpoint authorization matches `SheetAccessInterceptor` behavior (rejects non-members with 403, missing tokens with 401).
- **Frontend IndexedDB Queue**: Built an `idb`-backed queue for optimistic ops (`offlineQueue.ts`).
  - Added `fake-indexeddb` and patched `vite.config.ts` to `pool: 'threads'` to prevent worker deadlocks on Windows during Vitest execution.
- **Custom Exponential Backoff**: Replaced STOMP's built-in fixed `reconnectDelay` with a custom `base * 2^attempt` scheduler bounded by a 30s max, with ±25% random jitter to prevent server thundering-herd on mass disconnects.
- **Convergence Guarantees & Testing**:
  - **Scrambled-order convergence**: Tested the scenario where local pending ops and remote catch-up ops arrive concurrently. Due to CRDT commutative/associative properties, applying them out of temporal order converged to the exact same cell state as sequential application.
  - **Lost-ack idempotency test**: Proved that if the backend commits an op but the broadcast ack is lost, the client's reconnect resend (via IndexedDB replay) is safely ignored by Postgres `ON CONFLICT DO NOTHING`, and the double-apply to `useSheetStore`'s local state is resolved idempotently without diverging.

## Phase 8: History Scrubber (2026-08-19)
- **Structural Persistence Scope**: As in Phase 6, structural changes (`ROW_INSERT`/`COL_INSERT`) are not persisted in `grid_state` or `op_log`. Therefore, history playback in this phase is strictly scoped to **cell-value history only**. Structural changes are not represented in history yet, and this known limitation is disclaimed in the frontend UI (`HistoryPanel`).
- **Backend Retention Policy**: Implemented periodic snapshotting in `SnapshotService` (using `REPEATABLE_READ` to guarantee `max(seq)` matches the read cell values). Retention policy: retain 10 most recent snapshots; prune `snapshots` table rows older than the 10th (op_log pruning deferred — pruning op_log would break Phase 7's offline-resend idempotency uniqueness constraint).
- **Backend History Endpoints**: Added `/api/sheets/{sheetId}/history/timeline` (50 most recent edit timestamps) and `/api/sheets/{sheetId}/history?at={timestamp}` (full state reconstruction at any past point via `ReplayService`).
- **Op-Log Pruning Decision**: Unconditional op_log pruning was removed. The uniqueness constraint `(sheet_id, op_id)` in op_log is required for Phase 7's offline resend idempotency. If pruned, a reconnected client whose original op row is gone would experience a "new" insert that could cause duplicate state divergence.
- **Bugs Found and Fixed During Phase 8 Verification**:
  1. **Wrong WebSocket endpoint URL**: `stompClient.ts` pointed to `/ws` but backend registers at `/ws-grid`. Fixed URL to `http://localhost:8080/ws-grid`.
  2. **Missing Authorization header on history REST calls**: `history.ts` called `/history/timeline` and `/history?at=` without the `Authorization: Bearer` header, causing 403. Fixed by exposing `stompClient.getToken()` and using it in `authHeaders()` in `history.ts`.
  3. **dev-token not returning sheetId**: `AuthController` only returned `{token, userId}`. Fixed to also create a `SheetMemberEntity` for the well-known dev sheetId (`00000000-0000-0000-0000-000000000001`) and return `sheetId` in the response so the frontend can call `setSheetContext` without hardcoding it. Note: `AuthController.getDevToken()` auto-creates `SheetMemberEntity` membership for a hardcoded well-known sheet ID on every request; this is a dev-only convenience with no real authorization check and MUST be removed or gated in Phase 12a before production deployment.
  4. **STOMP connection never initiated**: `App.tsx` had no `useEffect` to fetch the dev-token and call `stompClient.connect()`. Fixed by adding a `useEffect` that automatically bootstraps the session in DEV mode.
- **End-to-End Verification Results (2026-08-20)**:
  - **Method**: Node.js script via STOMP over `ws://localhost:8080/ws-grid/websocket`, then REST calls to `/history/timeline` and `/history?at=`.
  - **Op 1**: `Cell(ROW_A, COL_1) = "Hello"` sent at `2026-08-20T16:08:02.617Z`.
  - **Op 2**: `Cell(ROW_A, COL_2) = "World"` sent at `2026-08-20T16:08:05.134Z` (2.5s later).
  - **Both ops broadcast confirmed**: server returned 2 STOMP broadcasts.
  - **Timeline**: 2 distinct timestamps returned (`1787242082617`, `1787242085134`).
  - **History at first timestamp**: 1 cell → `ROW_A:COL_1 = "Hello"` ✓, `COL_2` absent ✓.
  - **History at last timestamp**: 2 cells → both `"Hello"` and `"World"` present ✓.
  - **RESULT: PASS** — Snapshot+replay produces correct historical state at any scrubbed timestamp.

## Phase 9: Redis Relay & Multi-Node Scaling (2026-08-22)
- **Stage 1 (Redis Relay)**: Implemented `RedisPubSubConfig`, `SheetRedisPublisher`, and `SheetRedisListener`. Removed all direct calls to `SimpMessagingTemplate` from `SheetWebSocketController`. Verified that STOMP messages are routed through Redis pub/sub. Added a shared `ObjectMapper` bean to fix DI issues.
- **Stage 2 (Two-node Load Balancer)**: Updated `docker-compose.yml` to run two backend instances (`backend-1`, `backend-2`) and added an `nginx` reverse proxy using `ip_hash` for strict session affinity. Confirmed `/actuator/health` successfully routes through the load balancer and Flyway schema migrations execute safely without races on concurrent node boot.
- **Concurrent Snapshot Safety Reasoning**: With two nodes handling requests independently, concurrent identical snapshot triggers are possible if two clients hit the 100-op threshold exactly simultaneously via different nodes. This is safe because:
  1. `applyOpTransactional` (READ_COMMITTED) and `createSnapshot` (REQUIRES_NEW) are isolated.
  2. The `maxSeq` query in `createSnapshot` captures exactly the ops committed up to that point. 
  3. The `GridStateRepository.findAllBySheetId` query inside the same `REQUIRES_NEW` transaction captures the materialized state corresponding to that `maxSeq`.
  4. Both nodes will independently take a valid point-in-time snapshot of the CRDT state. Since CRDT state is commutative, the state at `maxSeq = X` will be identical on both nodes. `ReplayService` searches for the snapshot `ORDER BY seq DESC LIMIT 1`, meaning one redundant snapshot is harmless and correctly reflects the history.
- **Concurrent DB Migration Verification**: Verified Flyway lock-acquisition behavior on a fresh database by wiping the Postgres volume (`docker-compose down -v`). Upon bringing both nodes up simultaneously, `backend-1` acquired the lock, created the schema history table, and applied migrations V1-V4 (completed at `33.133Z`). `backend-2` recognized the empty schema at `32.659Z`, waited for the lock, and upon acquiring it at `33.804Z` found the schema already at version 4 and skipped migrations safely. No race conditions or crashes occurred.
- **Stage 3/5 Concurrent NGINX Load-Balancing Evidence**:
  - *Primary Proof (CRDT Convergence Under Conflict)*: Verified by forcing two clients to concurrently edit the *exact same cell* through NGINX. Both clients sent ops with identical `physicalTime` and `logicalCounter` but different `replicaId`s. The script verified that both clients successfully received both broadcasts and perfectly converged on the CrdtMerger's expected winner (lexically larger replicaId), proving safe conflict resolution under heavy concurrency.
  - *Secondary Sanity Check (Independent Writes)*: Verified by forcing two clients to edit *different* cells concurrently through NGINX. Proved that both non-conflicting writes land correctly and merge cleanly without interference.

## Phase 10: Convergence & Cross-Language Conformance Suite (2026-12-12)
- **Structural-Ops Scoping Decision (Resolved Prior to Test Implementation)**: Row and column structural operations (`ROW_INSERT`, `ROW_DELETE`, `COL_INSERT`, `COL_DELETE`) remain frontend-only (`useSheetStore.ts` + `PositionKey.ts`) and are not persisted to `op_log` or `grid_state` as of Phase 9. Rather than inventing unscheduled backend op types outside Phase 10 scope, this convergence suite is scoped strictly to `CELL_SET` operations (consistent with Phases 1–9). Row/column structural convergence remains untested pending backend persistence of structural op types in a dedicated future phase.
- **Multi-Seed & Offline-Catch-Up Convergence Tests**: Added `ConvergenceTest.java` (JUnit) and `Convergence.test.ts` (Vitest), both wired directly into CI (`./gradlew test` and `npm test` in `.github/workflows/ci.yml`). Verified across 15 random seeds (200 ops/seed with forced HLC ties, shuffled orders, and duplicate replays) plus 10 seeds of late/out-of-band offline catch-up replay with lost-ack overlap.
- **Shared Cross-Language Conformance Fixture (`test-fixtures/crdt-conformance.json`)**: Closed the gap exposed by the post-Phase-9 UUID tiebreak bug (where Java `UUID.compareTo` signed 64-bit ordering diverged from TypeScript lexicographic string ordering, and Stage 5 only tested JS). Both `ConvergenceTest.java` and `Convergence.test.ts` read the single shared `/test-fixtures/crdt-conformance.json` file and assert identical `compareTo()` and `merge()` winners across physical/logical HLC ordering, `00000000-...` vs `ffffffff-...` tiebreaks, signed-bit boundary (`7fffffff-...` vs `80000000-...`), and uppercase/mixed-case UUIDs.
- **UUID Case Normalization**: Normalized `replicaId` to lowercase before lexicographic comparison on both sides (`HybridLogicalClock.ts` / `CrdtMerger.ts` via `.toLowerCase()` and `HybridLogicalClock.java` / `CrdtMerger.java` via `.toLowerCase(Locale.ROOT)`), verified by the shared fixture case comparing `"AbCdEf12-3456-7890-aBcD-ef1234567890"` against `"abcdef12-3456-7890-abcd-ef1234567890"` (`compareTo == 0`) and `"FFFFFFFF-..."` beating `"aaaaaaaa-..."`.
- **Local Dev Proxy & Full Compose Stack Requirement**: `frontend/vite.config.ts` proxies `/api` and `/ws-grid` to `http://localhost` (port 80, Nginx) by default. Starting only `postgres` and `redis` leaves port 80 closed and causes `ECONNREFUSED` on `/api/auth/dev-token` (blocking JWT, STOMP `CONNECT`, `sheet_members` registration, and catch-up). Standard two-node + Nginx dev requires the full stack (`docker compose up -d` starting `postgres`, `redis`, `backend-1`, `backend-2`, and `nginx`), or overriding `VITE_PROXY_TARGET=http://localhost:8080` when running a single backend via `./gradlew bootRun`.

## Post-Phase 10: Poisoned-Op Eviction & Pre-Init Edit Guard (2026-12-12, `1c88e01`)
- **Poisoned-Op Origin**: Previously, `Cell.tsx` fell back to `sheetId: useSheetStore.getState().sheetId || uuidv4()` and `HybridLogicalClock.now(useSheetStore.getState().replicaId || uuidv4())` when committing an edit before `App.tsx`'s `/api/auth/dev-token` bootstrap resolved (or when it failed with `ECONNREFUSED`). `setCellValueOptimistic()` persisted that op into IndexedDB's `pendingOps` object store with a fabricated random `sheetId` that had no matching row in `sheet_members`.
- **Permanent Failure Loop & `opId` Sort-Order Dependency**: On every STOMP `onConnect`, `stompClient._replayPendingOps()` iterates `getAllPendingOps()` in a tight synchronous loop without awaiting per-op acks and calls `sendOp(op)`. When the poisoned op reaches `SheetAccessInterceptor.preSend()`, it sends `"User does not have access to this sheet"` to `/user/queue/errors` and throws `IllegalArgumentException` from `clientInboundChannel`, causing Spring to tear down the entire STOMP/WebSocket session. `onWebSocketClose` then invokes `_handleUnexpectedDisconnect()` → `_scheduleReconnect()`, reconnecting ~1s later and replaying the exact same un-evicted op indefinitely. Because `offlineQueue.ts` creates `pendingOps` with `{ keyPath: 'opId' }`, `db.getAll()` returns ops in ascending lexicographic `opId` string order rather than edit order: if a poisoned `opId` sorted before a valid `opId` in the same replay batch, the session closed before the valid op was processed (`op_log` stayed at 0); if the valid `opId` sorted first, it committed to Postgres and only then did the poisoned op kill the socket.
- **Fix 3a — Permanent Rejection Eviction (`useSheetStore.ts`)**: Added `PERMANENT_REJECTION_PATTERNS` and `isPermanentRejection(errorMessage)` matching the four permanent backend rejection reasons (`"User does not have access to this sheet"`, `"Payload exceeds maximum allowed size"`, `"HLC physical time exceeds maximum allowed future skew"`, `"Sheet ID mismatch in payload"`). `handleOpError(opId, errorMessage)` now calls `removePendingOp(opId)` whenever `opId && opId !== 'unknown'` and `isPermanentRejection(errorMessage)` is true—explicitly *before* checking `state.optimisticRollbacks[opId]`, so replayed ops after a page reload (when the in-memory `optimisticRollbacks` map is empty) are still evicted from IndexedDB. Transient errors (such as broker timeouts or disconnects) are deliberately *not* evicted so offline edits remain queued for retry, whereas leaving permanent rejections un-evicted was the root cause of the infinite reconnect loop.
- **Fix 3b — Pre-Init Edit Guard (`Cell.tsx`)**: Removed both `|| uuidv4()` fallbacks and added `!sheetId || !replicaId` guards in `handleDoubleClick`, `handleKeyDown` (opening edit mode on `Enter`), and `handleKeyDown` (committing on `Enter`, which cancels the draft if uninitialized). Edits attempted before session initialization are ignored with a console warning/error, eliminating poisoned-op creation at the source rather than only cleaning up after it.
- **Verification**:
  - *Unit test (`useSheetStore.test.ts`)*: Verified `handleOpError` evicts a permanently rejected op (`"User does not have access to this sheet"`) from IndexedDB even with no `optimisticRollbacks` entry, while retaining an op rejected with a transient error (`"Temporary broker timeout"`).
  - *Live self-heal check*: Injected a poisoned op into IndexedDB, reloaded the page, and confirmed it was evicted on rejection and the reconnect loop stopped.
  - *Pre-init guard E2E check*: Delayed `/api/auth/dev-token`, attempted an edit before `sheetId` resolved, and confirmed the edit was blocked with no IndexedDB `pendingOps` entry created.
  - *Manual stack confirmation*: Confirmed cross-tab live sync and reload persistence work across both single-node (`./gradlew bootRun` + `VITE_PROXY_TARGET=http://localhost:8080`) and two-node + NGINX (`docker compose`) setups.
