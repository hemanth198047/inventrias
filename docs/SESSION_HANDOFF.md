# Session handoff
_Last updated: 2026-12-23. Update at the end of every working session._

## Where things are
Project root `/mnt/user-data/outputs/retail-platform` (git repo). Only this folder is durable. **Uncommitted work:** `frontend/`, `infra/`, `scripts/*.sh|*.bat`, `.env.example`, `README.md`, `docs/*`, and the backend changes since the Phase 9 commit (two-step sign-in V13, user administration + session guard V14, CSV import, tests). An automatic safety check once blocked a commit of the infra files; commit only when the owner asks for it explicitly.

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
Backend: phases 1–9 plus two-step sign-in, user administration, session guard, CSV import. Last full run: 51 unit + 139 integration, 0 failures. Frontend: sign-in (with 2-step), forced password change, My account, counter, returns, dashboard, catalogue (create/activate/edit details, variants, barcodes and prices), tables (restaurant, flag-gated), loyalty redeem/adjust, books (P&L, trial balance, expenses), offers and loyalty, reports (schedule/run/CSV), labels (ZPL), import, stock, purchasing, transfers/counts, buyer, setup (tills/suppliers/customers), users, admin. 32 frontend tests pass; build OK; main flows verified in headless Chrome.

## Next
1. Commit when asked.
2. Remaining screens: edit products, promotions/loyalty, labels, report schedules, restaurant, accounting views.
3. Official-source check of GST rules and the BillMaxo comparison; performance measurements; Docker image build; Windows scripts; committed browser tests; offline mode in a real browser.
