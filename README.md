# GridSync

Real-time collaborative spreadsheet engine built from first principles with a Java 21 / Spring Boot 4.1.0 backend and a React + TypeScript frontend. Implements a Google Sheets-style spreadsheet interface (sticky `A1` row/column headers, formatting toolbar shell, and CRDT-synced formula bar over a virtualized grid), a Hybrid Logical Clock (HLC) + Last-Write-Wins (LWW) Register CRDT, fractional indexing, IndexedDB offline queuing, point-in-time history replay, ephemeral Redis-backed presence, and two-node horizontal scaling behind Nginx.

![Two-Tab Concurrent Editing Demo](docs/demo-concurrent-edit.gif)

*Two live browser tabs connected via Vite/Nginx to the two-node Spring Boot + Redis Pub/Sub stack, demonstrating formula-bar and inline cell edits, active `A1` headers, remote cursor overlays, and real-time CRDT convergence.*

---

## Architecture

```mermaid
flowchart LR
    C1["Browser Client A<br/>React + Zustand + CRDT + IDB"] -->|HTTP + STOMP WS| N["Nginx<br/>(:80, ip_hash)"]
    C2["Browser Client B<br/>React + Zustand + CRDT + IDB"] -->|HTTP + STOMP WS| N

    N --> B1["Spring Boot Node 1<br/>(:8081 -> 8080)"]
    N --> B2["Spring Boot Node 2<br/>(:8082 -> 8080)"]

    B1 -->|JDBC + Pessimistic Lock / ON CONFLICT| PG[("PostgreSQL 16<br/>op_log, grid_state,<br/>snapshots, sheet_members")]
    B2 -->|JDBC + Pessimistic Lock / ON CONFLICT| PG

    B1 <-->|"Pub/Sub: sheet:{id} & presence:{id}<br/>+ TTL keys presence:state:{sheet}:{user}"| R[("Redis 7<br/>(:6379)")]
    B2 <-->|"Pub/Sub: sheet:{id} & presence:{id}<br/>+ TTL keys presence:state:{sheet}:{user}"| R
```

### Key Subsystems
- **Spreadsheet Interface (`Toolbar`, `FormulaBar`, `HandRolledGrid` / `ReactWindowGrid`)**: Light-theme Google Sheets-style workspace featuring sticky scroll-synced `A1` column/row headers with active green selection highlights, an SVG formatting toolbar shell, and a divided `fx` formula bar sharing the exact optimistic CRDT commit path (`commitCellDraft`) with inline cell editing (`Cell.tsx`) over a virtualized 10k-row grid.
- **CRDT Convergence (`HybridLogicalClock` + `CrdtMerger`)**: Identical LWW-Register + HLC tiebreaking (case-normalized lexicographic UUID comparison) across Java and TypeScript, verified with a shared cross-language conformance fixture ([test-fixtures/crdt-conformance.json](test-fixtures/crdt-conformance.json)).
- **Fractional Indexing (`PositionKey`)**: Base-62 string midpoints with single-character random tiebreakers for collision-free row/column insertion without `O(n)` renumbering.
- **Durable Storage & Idempotency**: Atomic `INSERT ... ON CONFLICT DO NOTHING` on `(sheet_id, op_id)` in `op_log`, plus `INSERT ... ON CONFLICT` / `SELECT ... FOR UPDATE` merge in `grid_state` ([V2__persistence.sql](backend/src/main/resources/db/migration/V2__persistence.sql)).
- **Offline Queue & Catch-Up Replay**: Optimistic edits persist in IndexedDB (`idb`) while offline, fetch missed ops via `GET /api/sheets/{sheetId}/ops?sinceSeq=...` on exponential-backoff + jitter reconnect, and replay pending ops safely.
- **History Scrubber**: Periodic point-in-time snapshots (`SnapshotService`) + forward `op_log` replay (`ReplayService`) power timestamp scrubbing in `HistoryPanel`.
- **Isolated Ephemeral Presence**: Dedicated `presence:{sheetId}` Redis Pub/Sub channel + `30s` TTL keys refreshed by `10s` client heartbeats, `100ms` client-side cursor throttling, and `SessionDisconnectEvent` cleanup on graceful/ungraceful disconnect and server shutdown.
- **Security & Observability**: JWT + per-call `sheet_members` enforcement across every REST/WS endpoint, fail-closed `@Profile("dev")` gating on `/api/auth/dev-token`, per-connection Bucket4j rate limits on `/op` and `/presence`, explicit non-wildcard CORS, MDC `traceId` propagation across Nginx/Redis/STOMP errors, `/health` & `/ready` probes, and Prometheus metrics (`/actuator/prometheus`).

---

## Run Locally (Two-Node Stack with Docker Compose)

See [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) for the full operations runbook, production environment variable matrix, and health/metrics reference.

### 1. Start Infra + Both Backend Nodes + Nginx
From the repository root:
```bash
docker compose up -d --build
docker compose ps
```
> **Cold-clone / `release-assets.githubusercontent.com` CDN note:**  
> On some networks, one edge IPv4 address (`185.199.109.133`) for `release-assets.githubusercontent.com` times out inside Java's Gradle wrapper downloader. [backend/Dockerfile](backend/Dockerfile) now includes a Happy-Eyeballs `curl` fallback so `docker compose up -d --build` handles this automatically. If your environment still stalls downloading Gradle inside Docker, build with `--add-host`:
> ```bash
> docker build --add-host release-assets.githubusercontent.com:185.199.110.133 -t gridsync-backend-1 backend
> docker tag gridsync-backend-1:latest gridsync-backend-2:latest
> docker compose up -d --no-build
> ```

Verify readiness across both backend nodes through Nginx and directly:
```bash
curl -sf http://localhost/ready
curl -sf http://localhost:8081/ready
curl -sf http://localhost:8082/ready
```

### 2. Start the Frontend (Vite Dev Server)
```bash
cd frontend
npm ci
npm run dev
```
Open `http://localhost:5173` in **two browser tabs**. By default, [frontend/vite.config.ts](frontend/vite.config.ts) proxies `/api` and `/ws-grid` to `http://localhost` (Nginx load-balancing across `backend-1` and `backend-2`). Click **`[DEV] Seed 10k Rows`** inside the **`DEV TOOLS`** bar in both tabs to populate the grid and edit cells concurrently.

*(To run a single backend natively instead of Docker for `backend-1`/`backend-2`, start only Postgres and Redis via `docker compose up -d postgres redis`, run `SPRING_PROFILES_ACTIVE=dev ./backend/gradlew -p backend bootRun`, and start Vite with `VITE_PROXY_TARGET=http://localhost:8080 npm --prefix frontend run dev`.)*

---

## Running Tests

```bash
# Backend unit + Testcontainers integration suite (requires Docker)
./backend/gradlew -p backend test

# Frontend TypeScript check, build, lint, and Vitest suite
npm --prefix frontend run build && npm --prefix frontend run lint && npm --prefix frontend test
```

## Documentation
- [docs/DESIGN.md](docs/DESIGN.md) — Architecture, CRDT model, trade-offs, and phase plan
- [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) — Multi-node topology, env vars/profiles, CDN build workaround, and Actuator/Prometheus guide
- [docs/PROGRESS.md](docs/PROGRESS.md) — Phase-by-phase engineering log, bug postmortems, and verification history
