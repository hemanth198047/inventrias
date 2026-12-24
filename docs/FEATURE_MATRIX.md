# Feature matrix
Status words: **Built+tested** (automated backend tests exist and passed), **Built, UI not browser-tested**, **Sandbox** (works, no live provider), **Not built**.

| Area | Capability | Status |
|---|---|---|
| Foundation | Users, roles, per-location permissions, audit log, lockout, CSRF | Built+tested |
| Catalogue | Products, variants, barcodes, categories/brands/units, HSN, tax classes | Built+tested; catalogue screen is read-only |
| Inventory | Ledger, balances, FIFO + average cost, batches/expiry, reservations, reversals, reconciliation view | Built+tested |
| Purchasing | Suppliers, PO approve/receive, landed cost, 3-way bill match, payments, returns | Built+tested; UI covers PO create/approve/receive only |
| POS | Shifts, blind close, split tender, price/discount rules, returns, serials, UPI manual confirmation | Built+tested; counter UI not browser-tested |
| Accounting | Double-entry journal, COA, exports | Built+tested; no financial statements screen |
| Stock ops | Transfers, blind counts, repack, BOM, serial lookup | Built+tested |
| Pricing/loyalty | Promotions, points earn/redeem/reverse | Built+tested; Offers and loyalty screen (create/turn off offers, view points, redeem, adjust) |
| Comms | Consent, DLT flag, dedupe, queue | Sandbox only |
| Reports | Scheduled CSV (sales, valuation, low stock) | Built+tested |
| Labels | ZPL 50x25 | Built+tested; Labels screen renders and downloads ZPL (not tried on a printer) |
| Insights | Owner, executive, buyer views | Built+tested |
| Integrations | Signed webhooks, channel orders, stock-push log | Sandbox |
| Offline POS | Client queue + idempotent sync + exceptions | Built+tested (server); queue unit-tested |
| Restaurant | Tables, KOT, kitchen board | Built+tested; Tables screen (orders, kitchen status, billing) when the feature flag is on; checked once in headless Chrome |
| Security | Session auth, BCrypt, CSRF, deny-by-default | Built+tested |
| Security | MFA/TOTP, recovery codes, admin reset | Built+tested (browser-checked) |
| Security | User administration, roles per location, session guard | Built+tested; Users screen |
| Migration | Product, barcode and opening-stock CSV import | Built+tested: products, customers, suppliers and opening stock for one location (plain, batch, serial) from CSV, checked first, all-or-nothing, loaded once per item; sales history and party balances not importable |
| Returns | Credit notes with refund by cash/UPI/card/store credit | Built+tested; Returns screen |
| Setup | Tills, suppliers, customers, product creation | Screens built |
| Invoice register | Invoices screen | Built: search by number, customer name or phone and dates; status (paid, on credit, part/fully returned); full A4 invoice with recipient, HSN summary, amount in words, credit notes with proportional tax; 80 mm copy; collect customer dues (cash into an open till, UPI/card with reference). Read-only: sales are made at the counter. Not built: emailing/WhatsApp of invoices, PDF file download (browser Print → Save as PDF), per-invoice dues allocation |
| Receipts | Browser print | Built: invoice text with seller, GSTIN, HSN and rate per line, formatted for 80 mm paper; checked as PDF only, not on a printer; no thermal driver |
