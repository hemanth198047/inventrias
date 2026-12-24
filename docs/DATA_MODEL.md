# Data model (summary; the migrations are the authority)
V1 entity, location, user, role, permission, audit_log, document numbers · V2 category, brand, product, variant, barcode, tax class/rule · V3 stock_ledger (append-only), stock_balance, cost layers, batches, reservations, `v_stock_reconciliation` · V4 supplier, PO, receipt, bill, payment, supplier return · V5 account, journal entry/line (balanced by constraint trigger) · V6 customer, till, shift, sale, sale line, payment, return · V7 transfer, count, serial_unit, conversion, BOM · V8 promotion, loyalty_ledger · V9 message, report schedule/run, label · V10 supplier terms, indexes for insights · V11 integration connection, channel order, webhook event, stock_push_log · V12 offline_sale_exception, restaurant tables/KOT.
Conventions: UUID keys; money `numeric(14,2)`; quantities `numeric(14,3)`; `version` + `updated_at` maintained by trigger on mutable tables; ledgers are insert-only.

## Later migrations
- **V13** `user_mfa`, `mfa_recovery_code`: two-step sign-in. The secret is stored encrypted (AES-GCM, key from `MFA_ENCRYPTION_KEY`); recovery codes are stored as SHA-256 hashes.
- **V14** `app_user.password_changed_at`: sessions older than the last password change are refused.
- **V15** `sale_line.hsn_sac`: the HSN/SAC code in force when the sale was made, so reprinting an old invoice never shows a later change. Sales made before V15 were filled from the product's code at migration time (best effort).
- **V16** `password_reset_token`: hashed single-use reset tokens with expiry.
- **V17** `historic_sale`: archived sales from a previous system (unique per business and invoice number); no ledger, journal or tax-register rows.
- **V19** `gst_series`: one letter per extra GSTIN, used to give each registration its own invoice/credit-note series.
- **V18** `kot.split_no`, `kot.split_from`: several open bills per table (unique open bill per table and split number).
