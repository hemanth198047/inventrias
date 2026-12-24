# GST review package (for your CA or tax professional)
This system does not claim GST compliance, certification or any link to the GST portal. This page lists what it does, so a professional can check it quickly. Nothing here is legal advice, and the "questions" below are open until a professional answers them.

## What the system does with GST
- **Rates** are data (`tax_rule` rows with a valid-from date and a free-text source reference), not code. The shipped demo data and test fixtures use example rates that are **not** legal references. Nobody has checked the rates in a live installation except the owner.
- **Tax-inclusive prices.** Shelf price is tax-inclusive. Taxable value = gross ÷ (1 + rate), rounded half-up to the paisa; tax = gross − taxable, so the customer pays exactly the shown price. Intra-state: CGST is half of the tax rounded half-up and SGST takes the remainder. Inter-state: all as IGST. Cess is supported as a separate percentage.
- **Intra- or inter-state** = the selling location's state vs the customer's state (a customer without a GSTIN is treated as intra-state). The location's own GSTIN and state are used when set, otherwise the business's.
- **Invoice number.** `INV/26-27/000123` style (the business's own GSTIN; each other GSTIN used by a location gets its own series `IA/..`, `IB/..`, credit notes `XA/..`, assigned on first use, so every registration's serial is consecutive): consecutive within the fiscal year (April to March), at most 16 characters (CGST Rule 46(b) limit; this was found and fixed on 2026-12-24 - earlier builds issued 18-character numbers). Credit notes use `CN/26-27/000123`. The system refuses to issue a longer number rather than break the limit.
- **Invoice contents** (screen, A4 or 80 mm): seller legal name, location, address, seller GSTIN (location GSTIN overrides the business GSTIN), invoice number, date and time, customer name and GSTIN (if chosen), per line: name, SKU, HSN/SAC as at the time of sale, GST %, quantity, price, line total; then taxable value, CGST/SGST/IGST/cess, round-off, total, payments. Below the total it prints the amount in words (Indian grouping), and an HSN/SAC summary (taxable value and tax per HSN and rate) when every line has an HSN and a taxable value; a "Place of supply: state code NN" line appears only when the customer's GSTIN supplies it (for customers without a GSTIN the system does not guess). The heading says "Invoice", not "Tax invoice".
- **Returns** create a credit note per return, with taxable value and tax reversed in proportion.
- **GST sales register export** (CSV): one row per invoice line and per credit-note line, with seller GSTIN, state and location, document number, date, customer GSTIN, supply type, HSN/SAC, rate, taxable value, CGST/SGST/IGST/cess, total. It is working data for your accountant, **not a GSTR-1/GSTR-3B return**, and carries a notice saying so.
- **Places of business.** A location may have its own GSTIN and state. The system checks that the GSTIN's first two digits match the location's state and that characters 3-12 match the business PAN. It does not check that the GSTIN is registered. Moving stock between two locations with different GSTINs is refused (it is a supply that needs its own document); record it as a sale and a purchase.
- **Purchases.** Supplier bills record input GST by supplier state vs receiving location state. Whether input credit is eligible is **not** decided by the system.
- **Opening balances** are booked without GST (the tax belongs to the earlier period).

## Not built (do not rely on the system for these)
E-invoicing (IRN/QR from the IRP), e-way bills, reverse charge, composition-scheme bills of supply, TDS/TCS, GSTR filing or reconciliation with GSTR-2B, input-tax-credit eligibility rules, export/SEZ supplies, credit/debit notes issued without a sale, multiple tax rates inside one bundled item, signature block, recipient address, place of supply for customers without GSTIN.

## Questions for the professional
1. Is the "Invoice" layout acceptable for your registration type and turnover, or must it read "Tax Invoice" / "Bill of Supply"? Which of the items in Rule 46 (and Rule 54 for credit notes) are missing for your business (for example place of supply, amount in words, recipient address, HSN digits required at your turnover)?
2. Is the rounding method (inclusive price, tax = gross − taxable, CGST half rounded up) acceptable, and is rounding the invoice total to the rupee ever required? (Round-off is off by default.)
3. Is one series per GSTIN (letter prefix for registrations other than the main one) what you want, or do you want one series per location?
4. Is treating a customer without GSTIN as intra-state correct for your sales to unregistered customers in other states (place-of-supply rules for goods)?
5. For stock moved between your own locations in different states: which document do you want (delivery challan, tax invoice)? Today the move is refused.
6. How should the sales register be shaped for your GSTR-1 preparation (B2B/B2C split, HSN summary, document-issued summary)?
7. Does the 16-character invoice number with the `/` character suit your portal uploads and accounting software?
8. Opening balances and the archived sales history: is carrying balances in as of a date, without GST, the treatment you want for your books?

## How to review it quickly
Sign in with the demo profile, make a sale to a customer with GSTIN and one without, return part of it, then open the printed invoice, the credit note and the GST sales register CSV (Admin page). The numbers shown there are exactly what the system holds.
