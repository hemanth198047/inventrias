# Product scope
**Customer:** Abhis Corner, a retail shop in Bengaluru, India; designed to grow to several locations plus a head office.
**Goal:** one system for stock, billing, buying, basic books, customers and owner insight, with GST-correct arithmetic.

## In scope (built)
Catalogue (variants, barcodes, batches, expiry, serial/IMEI items, MRP) · inventory ledger with FIFO and weighted-average cost, reservations, reversals · purchasing (suppliers, POs, receipts with landed cost, bills, payments, supplier returns) · POS (tills, shifts, split payments, returns, promotions, loyalty, customer dues and store credit) · operational double-entry accounting · transfers, stock counts, repack/BOM, serial tracking · label rendering (ZPL) · scheduled CSV reports · message queue (sandbox provider) · owner/executive/buyer insights · reorder suggestions · sandbox marketplace/webhook integrations · accounting exports · offline sale queue · optional restaurant (tables, KOT) module, off by default · PWA shell.

## Out of scope / not claimed
Filing GST returns, e-invoicing/e-way bill submission, any government integration or certification · live payment gateways · live marketplace or WhatsApp/SMS providers · payroll · full statutory accounting (the books are operational, not an audited ledger) · multi-currency · native mobile apps (PWA only).
