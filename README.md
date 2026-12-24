# Retail platform (pilot: Abhis Corner, Bengaluru)

A modular-monolith retail system: inventory ledger, point of sale, purchasing, operational accounting, customers and loyalty, reports, India GST arithmetic, and sandboxed integrations. One Spring Boot service, one PostgreSQL database, one React app.

**Status: code-complete for the planned phases, not production-proven.** Backend has 249 automated tests (53 unit, 196 integration against real PostgreSQL). The frontend builds, has 41 unit/component tests, and `frontend/e2e/smoke.mjs` is a committed browser smoke test (sign-in, every screen, a sale, an offline sale, closing the till, a refused import) that passed against the real backend on 2026-12-23; other flows were walked through manually in headless Chrome. The Docker images have never been built (Docker Hub is unreachable from the build sandbox). A first local performance measurement is in `docs/PERFORMANCE.md`. Read `docs/KNOWN_LIMITATIONS.md` before relying on it. `docs/VERIFICATION_CHECKLISTS.md` lists what only real equipment can confirm (Docker, Windows, phones, printers) and `docs/GST_REVIEW_PACKAGE.md` is the hand-over for a tax professional.

## Quick start (local trial)
Requires Java 21, Maven, Node 20+, PostgreSQL 16.
```
# database
createdb retail   # or use your own; then:
export DB_URL=jdbc:postgresql://localhost:5432/retail DB_USER=retail DB_PASSWORD=...
export BOOTSTRAP_OWNER_PASSWORD='choose-a-long-one'
export SPRING_PROFILES_ACTIVE=demo      # optional: loads fictional demo data. Never use against real data.
cd backend && mvn -B package && java -jar target/retail-platform-0.1.0-SNAPSHOT.jar
# frontend (separate terminal)
cd frontend && npm install && npm run dev      # http://localhost:5173, proxies /api to :8080
```
The first sign-in is the owner account; you must change the starting password.
Docker: `infra/docker-compose.yml` (needs `POSTGRES_PASSWORD`; copy `.env.example` to `.env`). Scripts: `scripts/start.sh|bat`, `stop.sh|bat`, `backup.sh`, `verify-backup.sh`, `restore.sh`.

## Layout
`backend/` Spring Boot (Java 21, JdbcClient, Flyway V1–V19) · `frontend/` React + TypeScript + Vite PWA · `infra/` Compose, Dockerfiles, nginx · `scripts/` · `docs/`

## Rules this project keeps
Money is decimal (never floating point). Stock changes only through the append-only ledger; mistakes are reversed, not deleted. Integrations are sandbox-only and labelled so. Secrets live in environment variables, never in the repo. Nothing sends real messages, takes real payments, or changes marketplace stock.

## Docs
See `docs/`. Start with `PRODUCT_SCOPE.md`, `ARCHITECTURE.md`, `KNOWN_LIMITATIONS.md`, `SESSION_HANDOFF.md`.
