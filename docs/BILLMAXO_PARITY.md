# BillMaxo parity
**Caveat:** BillMaxo's feature list was gathered earlier from secondary public sources only, not from its own official documentation or a trial. Treat every row as unverified. No BillMaxo code, screens or database were copied, accessed or reverse-engineered.

Parity is judged by *capability*, never by copying interface. Where this file says "covered" it means this platform has a comparable capability, not that behaviour matches.

| Capability | Here |
|---|---|
| Billing/POS with GST invoices | Covered (server); counter UI basic |
| Inventory with batches/expiry | Covered |
| Purchase orders and supplier bills | Covered |
| Multi-location and transfers | Covered |
| Barcode labels | ZPL rendering only; no designer |
| Loyalty and customer messaging | Loyalty covered; messaging sandbox only |
| Reports | Fixed set of CSV reports and dashboards |
| Mobile owner app | PWA only |
| Marketplace/online sync | Sandbox only |
| Accounting-software export | Journal and GST sales register CSV |
| GST return filing | Not covered, by design |
| Import from BillMaxo | Not built |
Gaps to close before claiming parity: verify the list against official sources; UIs for catalogue editing, customers, promotions, labels, reports; live adapters; migration import.
