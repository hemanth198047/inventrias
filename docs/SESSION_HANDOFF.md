# Session handoff

_Last updated: 2026-12-15. Update this at the end of every working session._

## Where things are
Project root: `/mnt/user-data/outputs/retail-platform` (git repo; commit after every slice). The sandbox was reset once and lost work; only this folder is durable.

## Build and test (all commands actually used)
```
pg_ctlcluster 16 main start   # then: su postgres -c "psql -qc \"ALTER USER postgres PASSWORD 'postgres'\""
cd backend
mvn -B test                                                            # unit tests (core library)
mvn -B test-compile failsafe:integration-test failsafe:verify          # integration tests vs real PostgreSQL (TEST_PG_URL/USER/PASSWORD)
```

## Done and verified (real runs)
| Slice | Content | Evidence |
|---|---|---|
| Core library | Money, quantity/UoM, GST arithmetic, GTIN/IMEI, access policy, password policy | 37 unit tests |
| Phase 1 | Org/locations/users/roles/permissions, audit (append-only), catalogue, barcodes, auth+CSRF+lockout | SchemaIT 16, ApiIT 13 |
| Phase 2 | Inventory ledger, balances, FIFO layers + weighted average, reservations, reversals, batches/expiry | InventoryIT 12 (incl. 24-thread last-unit test; removing the row lock makes it fail) |
| Phase 3 | Suppliers, POs, goods receipt with landed cost, 3-way bill matching, payments, supplier returns, payables | ProcurementIT 11 (incl. concurrent double-payment) |

## Not done yet
See `KNOWN_LIMITATIONS.md` (to be written) and the task list. Frontend must be rebuilt (lost in the reset); POS, tills, accounting, pricing/loyalty, CRM, reports, labels, mobile apps, omnichannel, migration, KOT, docs.

## Decisions to remember
- Spring Boot 4.1.3, JdbcClient (no JPA), session cookie + CSRF, deny-by-default permissions re-read per request.
- Catalogue is central: read at any location, write needs all-location grant.
- Rates are data (`tax_rule` with source), never constants; items without a tax class are refused on tax documents.
- Optimistic locking: tables with `touch_updated_at` trigger bump `version` on every UPDATE (so clients must send the latest version they read).
