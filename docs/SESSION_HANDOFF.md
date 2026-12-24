# Session handoff
_Last updated: 2026-12-24._ Update at the end of every working session._

## Where things are
Project root `/mnt/user-data/outputs/retail-platform` (git repo). Only this folder is durable. Everything is committed and pushed to `main` of https://github.com/hemanth198047/inventrias (no credentials are stored in the repo or its remote URL). Commit and push after each finished batch (standing instruction).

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
Backend: phases 1–9 plus two-step sign-in, user administration, session guard, CSV import. Last full run: 53 unit + 200 integration, 0 failures (2026-12-24). Also: customer/supplier import, batch receiving, QR codes, invoice details (seller, HSN snapshot), business/location settings, committed smoke test `frontend/e2e/smoke.mjs`. Frontend: sign-in (with 2-step), forced password change, My account, counter, returns, dashboard, catalogue (create/activate/edit details, variants, barcodes and prices), tables (restaurant, flag-gated), loyalty redeem/adjust, books (P&L, trial balance, expenses), offers and loyalty, reports (schedule/run/CSV), labels (ZPL), import, stock, purchasing, transfers/counts, buyer, setup (tills/suppliers/customers), users, admin. 41 frontend tests pass; build OK; main flows verified in headless Chrome.

## Next
1. Commit when asked.
2. Remaining screens: edit products, promotions/loyalty, labels, report schedules, restaurant, accounting views.
3. Official-source check of GST rules and the BillMaxo comparison; performance measurements; Docker image build; Windows scripts; committed browser tests; offline mode in a real browser.

## 2026-12-24 batch (all committed and pushed)
Done: serial receiving on purchase receipts (+reversal rules); opening-stock CSV import (plain/batch/serial); password reset by email (V16, off by default, tested against a local SMTP listener); offline reload keeps the till menu (cached `Me` in localStorage, cleared on sign-out/401); PNG icons; performance script `scripts/perf/perf.py` and measured numbers; compose passes UPI and mail settings; `.dockerignore`; `.gitattributes` (CRLF for `.bat`); hint text fixed to the real 10-character password minimum.
Not possible here: Docker image builds (Docker Hub blocked), Windows script runs, real SMTP/provider delivery.
Still open: sales-history and party-balance import; separate place of business with its own state/GSTIN; table split/transfer; real-device PWA/printer tests; GST rules review by a professional; more committed browser tests (the PWA and reset checks are scripts outside the repo).

## 2026-12-24 second batch (committed and pushed)
Done: customer/supplier opening-balance import (once per party, no GST, V-less: journals + supplier_bill); sales-history archive import (V17) with search and monthly totals; per-location GSTIN/state validation (state code and PAN) and refusal of stock transfers between different GSTINs; GST register now shows seller GSTIN/state per row; restaurant table split and move/merge (V18); invoice and credit-note numbers shortened to 16 characters (`INV/26-27/000075`) to meet CGST Rule 46(b); `docs/GST_REVIEW_PACKAGE.md`, `docs/VERIFICATION_CHECKLISTS.md`, `scripts/verify-docker.sh|.bat`.
Cannot be done here (hand to a person with the equipment): run the verify-docker scripts, Windows runs, real phone install and printers, CA review. None of these is claimed as verified.
Later the same day: amount in words, HSN summary and place of supply on the invoice; committed browser tests (`npm run e2e`, `npm run e2e:flows`); one invoice/credit-note series per GSTIN (V19); loyalty-points and store-credit opening import. Decision recorded: inter-GSTIN stock moves stay refused (no delivery challan) because the right document is for the accountant to decide.
Invoices screen added (register, A4 invoice, credit notes, collect dues; `GET /api/sales/invoices/{id}/document`; InvoiceModuleIT 4 tests; flows e2e now 11 steps). The customer-dues collection API existed but had no screen until now.
Ideas next (not required for code-complete): delivery challan / tax invoice for inter-GSTIN moves, recipient address and signature block on the invoice, committed browser tests for every screen.
