# Decisions
1. Modular monolith, PostgreSQL only; no broker/cache until measured need.
2. JdbcClient + SQL over JPA: ledger and locking logic stays explicit.
3. Money as `numeric`/BigDecimal; frontend preview uses integer paise; the server computes truth.
4. Session cookie auth with CSRF rather than tokens in browser storage.
5. Tax-inclusive selling prices (Indian retail norm); rates stored as data with a source.
6. Integrations are sandbox-only by schema constraint, not just by convention.
7. Offline sales are idempotent by client id; failures are parked, never dropped.
8. Restaurant module behind a feature flag, default off.
9. Service worker never caches API calls.
10. Demo data only under the `demo` profile.
