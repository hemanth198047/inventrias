# Session handoff
_Last updated: 2026-12-23. Update at the end of every working session._

## Where things are
Project root `/mnt/user-data/outputs/retail-platform` (git repo). Only this folder is durable. **Committed (cfe2337, 2026-12-23):** `frontend/`, `infra/`, `scripts/`, `docs/` as they were then. **Uncommitted:** all backend changes since Phase 9 (V13 two-step sign-in, V14 user administration + session guard, V15 invoice print details, CSV imports, entity settings, batch fix, tests), `README.md`, `.env.example`, and frontend/docs changes made after cfe2337. An automatic safety check once blocked a commit of the infra files; commit only when the owner asks for it explicitly.

## Build and test (commands actually used)
```
pg_ctlcluster 16 main start        # PGPASSWORD=postgres, user postgres
cd backend && TEST_PG_URL=jdbc:postgresql://localhost:5432/ TEST_PG_USER=postgres TEST_PG_PASSWORD=postgres \
  mvn -B test-compile surefire:test failsafe:integration-test failsafe:verify
# frontend: the output mount has no symlink support, so install/build in a scratch copy:
mkdir /home/claude/fe && cp -r frontend/. /home/claude/fe && cd /home/claude/fe && npm install && npx tsc --noEmit && npx vitest run && npx vite build
# run for a browser check: java -jar backend/target/*.jar with DB_URL/DB_USER/DB_PASSWORD, BOOTSTRAP_OWNER_PASSWORD (must not contain "owner"),
#   MFA_ENCRYPTION_KEY, SPRING_PROFILES_ACTIVE=demo ; then `npx vite` in the scratch copy (proxies /api to :8080). Headless Chrome is at /usr/bin/google-chrome (playwright for Python is installed).
```
Run scripts with `bash scripts/x.sh` (mount is noexec).

## State
Backend: phases 1–9 plus two-step sign-in, user administration, session guard, CSV import. Last full run: 51 unit + 155 integration, 0 failures. Also: customer/supplier import, batch receiving, QR codes, invoice details (seller, HSN snapshot), business/location settings, committed smoke test `frontend/e2e/smoke.mjs`. Frontend: sign-in (with 2-step), forced password change, My account, counter, returns, dashboard, catalogue (create/activate/edit details, variants, barcodes and prices), tables (restaurant, flag-gated), loyalty redeem/adjust, books (P&L, trial balance, expenses), offers and loyalty, reports (schedule/run/CSV), labels (ZPL), import, stock, purchasing, transfers/counts, buyer, setup (tills/suppliers/customers), users, admin. 41 frontend tests pass; build OK; main flows verified in headless Chrome.

## Next
1. Commit when asked.
2. Remaining screens: edit products, promotions/loyalty, labels, report schedules, restaurant, accounting views.
3. Official-source check of GST rules and the BillMaxo comparison; performance measurements; Docker image build; Windows scripts; committed browser tests; offline mode in a real browser.
