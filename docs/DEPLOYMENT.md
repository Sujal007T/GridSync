# GridSync Deployment & Operations Guide

## Architecture Overview
GridSync runs as a stateless two-node Spring Boot cluster behind Nginx, backed by PostgreSQL for durable CRDT storage and Redis for cross-node pub/sub + ephemeral presence TTL state:

- **`nginx` (`:80`)**: Reverse proxy with `ip_hash` session affinity across `backend-1` and `backend-2`, forwarding WebSocket upgrade headers (`Upgrade`, `Connection`) and preserving `X-Trace-Id`.
- **`backend-1` (`:8081 -> :8080`) & `backend-2` (`:8082 -> :8080`)**: Spring Boot 4.1.0 / Java 21 nodes sharing:
  - **PostgreSQL 16 (`:5432`)**: Durable `op_log`, `grid_state`, `snapshots`, and `sheet_members` tables (Flyway migrations V1–V4).
  - **Redis 7 (`:6379`)**: Two isolated pub/sub channels — `sheet:{sheetId}` for durable cell ops (`SheetRedisPublisher` / `SheetRedisListener`) and `presence:{sheetId}` + `presence:state:{sheetId}:{userId}` TTL keys for ephemeral presence (`PresencePublisher` / `PresenceRedisListener`).
- **Frontend (`:5173` in Vite dev)**: React + TypeScript UI proxying `/api` and `/ws-grid` to `http://localhost` (Nginx) by default, or `VITE_PROXY_TARGET=http://localhost:8080` for single-node local dev.

---

## Building & Running the Stack

### Local Two-Node Stack (Docker Compose)
```bash
docker compose up -d --build
docker compose ps
```
> **Docker build CDN note (`release-assets.githubusercontent.com`)**:  
> During Phase 11/12 container rebuilds on macOS, one of `release-assets.githubusercontent.com`'s edge IPv4 addresses (`185.199.109.133`) timed out inside Java's single-IP wrapper fetcher.  
> `backend/Dockerfile` now caches the Gradle layer prior to `COPY src src` and falls back to Happy-Eyeballs `curl` automatically. If an isolated environment still stalls during `docker build`, force a working CDN IP at build time:
> ```bash
> docker build --add-host release-assets.githubusercontent.com:185.199.110.133 -t gridsync-backend-1 backend
> docker tag gridsync-backend-1:latest gridsync-backend-2:latest
> docker compose up -d --no-build
> ```

### Single-Node Local Dev (Outside Docker for Backend)
1. Start Postgres & Redis:
   ```bash
   docker compose up -d postgres redis
   ```
2. Run backend with `dev` profile enabled (required for `/api/auth/dev-token`):
   ```bash
   SPRING_PROFILES_ACTIVE=dev ./backend/gradlew -p backend bootRun
   ```
3. Run frontend pointing Vite proxy at `:8080`:
   ```bash
   VITE_PROXY_TARGET=http://localhost:8080 npm --prefix frontend run dev
   ```

---

## Environment Variables & Spring Profiles

| Variable | Local Dev (`docker-compose.yml`) | Production Deployment | Purpose |
| :--- | :--- | :--- | :--- |
| `SPRING_PROFILES_ACTIVE` | `dev` | `prod` (or **unset**) | **Fail-closed dev-token gate.** `AuthController.getDevToken()` and `DevSheetMembershipProvisioner` (`@Profile("dev")`) are active **only** under `dev`. Leaving it unset or setting `prod` returns `403` and disables auto-membership. |
| `JWT_SECRET` | Dev test key in `docker-compose.yml` | Strong random ≥256-bit secret via vault/secrets manager | HMAC signing key for JWTs (`JwtService`). Must match across `backend-1` and `backend-2`. |
| `CORS_ALLOWED_ORIGINS` | Defaults to `http://localhost:5173,http://localhost,http://127.0.0.1:5173` | Exact frontend origin(s), comma-separated (e.g. `https://app.example.com`) | Explicit non-wildcard CORS policy enforced on both `/api/**` and `/ws-grid`. Wildcard `*` fails startup fast. |
| `SPRING_DATASOURCE_*` / `SPRING_FLYWAY_*` | Compose Postgres creds (`gridsync`) | Managed Postgres TLS JDBC URL & credentials | Database connectivity + schema migrations. |
| `SPRING_DATA_REDIS_HOST` / `PORT` | `redis` / `6379` | Managed Redis host/port | Cross-node pub/sub relay and presence TTL keys. |
| `presence.ttl-seconds` | `30` (default) | `15`–`30` | TTL for `presence:state:{sheetId}:{userId}` keys refreshed by `10s` client heartbeats. |

> **Important Auth Notice**: GridSync's `/api/auth/dev-token` is strictly a portfolio/demo convenience gated behind `@Profile("dev")`. A real production deployment must run without the `dev` profile and replace `AuthController` with real identity verification (OAuth2/OIDC or salted password auth) and explicit sheet ACL management.

---

## Health Probes, Metrics & Graceful Shutdown
- **Liveness**: `GET /health` (`200 UP` while JVM/app context is alive).
- **Readiness**: `GET /ready` (`200 UP` only when `readinessState`, Postgres `db`, and `redis` health indicators are all `UP`; returns `503` if Postgres or Redis is unreachable or while draining during shutdown).
- **Metrics**: `GET /actuator/prometheus` exposes:
  - `gridsync_ops_applied_total` (op throughput via `applyOpTransactional`)
  - `gridsync_merge_conflicts_total` (counts **only** contested lock-and-merge ops hitting an existing row via `findWithLockBySheetIdAndRowIdAndColId`, excluding uncontended first inserts)
  - `gridsync_websocket_sessions` (per-node active STOMP session gauge)
  - `redis_publish_errors_total` / `redis_presence_publish_errors_total` (Redis pub/sub failure counters)
- **Structured Logging (`MDC`)**: Every log line emits `node`, `traceId`, and `sessionId`. `traceId` propagates across HTTP `X-Trace-Id`, WebSocket STOMP sessions, Redis pub/sub envelopes between `backend-1` and `backend-2`, and `/user/queue/errors` JSON frames.
- **Graceful Shutdown**: `server.shutdown=graceful` + `WebSocketGracefulShutdownCoordinator` flips `/ready` to `503`, rejects new WS handshakes, closes open sessions (`CloseStatus.GOING_AWAY`), and waits for `SessionDisconnectEvent` handlers to clear `presence:state:*` keys in Redis before tearing down the context.
