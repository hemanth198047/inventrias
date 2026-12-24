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
11. Invoice and credit-note numbers are capped at 16 characters (CGST Rule 46(b)); short fiscal year in the number.
12. One invoice series per GSTIN: the business GSTIN keeps INV/CN, each other GSTIN gets a letter series (IA.., XA..) on first use.
13. Stock moves between two different GSTINs are refused rather than producing a delivery challan: it is a taxable supply and the correct document is for the business's accountant to choose.
14. Imported opening balances, points and store credit are loaded once per party and booked against opening-balance equity without GST; imported sales history is an archive only (no stock, ledger or GST effect).
15. Table splits keep several open bills per table (split number), each paid on its own with one payment method.
16. Things that need real equipment or a professional (Docker/Windows runs, phones, printers, GST review) are handed over as scripts and checklists and are listed as unverified, never claimed.
