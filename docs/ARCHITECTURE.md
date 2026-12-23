# Architecture
Modular monolith, one deployable. Packages under `com.abhis.retail`: identity, org, audit, catalogue, inventory, purchasing, accounting, sales, stockops, pricing, loyalty, comms, reports, labels, planning, insights, integrations, offline, restaurant, tax, core (pure arithmetic, no I/O), common, config.
- **Data access:** Spring `JdbcClient` with explicit SQL; no JPA. Flyway migrations V1–V12; demo data is a repeatable migration in a separate folder loaded only under the `demo` profile.
- **Consistency:** `InventoryEngine.post` takes a row lock (`FOR UPDATE`) on the stock balance inside a mandatory transaction, writes an append-only ledger row, updates FIFO layers and average cost, and checks idempotency keys. Removing the lock makes the concurrency test fail (mutation check done once).
- **Security:** session cookie + double-submit CSRF; `AccessPolicy` is deny-by-default; permissions are re-read per request; webhooks use HMAC-SHA256 with a 5-minute window and are exempt from CSRF only on that path.
- **Errors:** RFC 9457 ProblemDetail; 4xx mapped explicitly, unexpected errors 500 without internals.
- **Background work:** `@Scheduled` dispatcher for messages and reports; messages go through an outbox table. No broker.
- **Frontend:** React 19 SPA, same-origin `/api`; service worker caches the shell only, never API responses. nginx serves it and proxies `/api`; `/actuator` is not proxied.
- **Deployment:** Docker Compose (db, backend, frontend). Images have not been built in this environment.
