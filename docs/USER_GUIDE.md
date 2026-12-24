# User guide
**Sign in** with the account you were given; change the starting password when asked (12+ characters).
**Counter:** choose location and till; open the shift with the cash in the drawer; scan items; for phones and other serial items scan each unit's IMEI/serial; enter payments (split if needed); press Complete sale. For UPI, only type the reference after the money shows in your bank app. At the end of the day close the shift by counting the cash; the expected figure appears only after you submit.
**No connection:** sales are saved on this device and sent later; they have no invoice number until then and stock is not checked. A sale the server cannot bill appears under Admin → Offline exceptions.
**Purchasing:** draft an order, a manager approves it, then receive goods against it. **Transfers and counts:** create and send, receive at the other end (give a reason for any shortage); counts are blind and a manager approves adjustments.
**Dashboard** (owners/managers) and **Buyer** pages are read-only views.
**Returns:** find the invoice by number, enter the quantity and condition, give a reason, and choose how to refund (cash needs an open till).
**Setup:** add tills, suppliers and customers. **Catalogue:** add products (they start as drafts; press Activate) or load many at once from **Import** (a CSV file; it is checked first and nothing is saved until you confirm).
**Users (owners):** add people with a temporary password and a role (for one location or all); they must change the password at first sign-in. Disable a person when they leave: they are signed out at once. **My account:** turn on two-step sign-in with an authenticator app and keep the recovery codes safe.
Not available in the screens yet: changing item type, tracking mode or unit of an existing product (deliberately locked), and deleting or merging products.

## Changing prices, books, offers, reports and labels
- **Catalogue → Prices**: change MRP, cost or selling price of an item. The selling price cannot exceed MRP, and the change is recorded in the audit trail.
- **Books** (needs accounting access): profit and loss, trial balance, account history, money owed to and by you, and a form to record shop expenses.
- **Catalogue → Edit**: change name, description, category, HSN, GST class and warranty; add a variant; add another barcode to a variant.
- **Offers and loyalty**: add or turn off item offers; find a customer to see points, redeem points into store credit (the shop sets a minimum) or adjust points with a reason.
- **Tables** (only when the restaurant feature is switched on with `RETAIL_FEATURES_RESTAURANT=true`): open an order for a table, add items, move items through the kitchen, and bill the table. The bill shown before payment is an estimate from current selling prices; the invoice is final. A till shift must be open at that location.
- **Reports**: schedule a report, run it now, and download the CSV once a run shows OK.
- **Labels**: add items and download ZPL label text for a Zebra-style printer.

## Business details, invoices, importing and receiving batches
- **Setup → Business details** (owner): shop name, legal name, PAN, GSTIN and state code. They print at the top of every invoice. The format of the GSTIN and PAN is checked and the two must agree with each other and with the state; whether the number is registered is not checked.
- **Setup → Locations**: address and, only if a place is registered separately, its own GSTIN. Otherwise the business GSTIN is used.
- **Invoices**: after a sale, *Print* prints only the invoice, sized for 80 mm receipt paper. The HSN code printed is the one the item had when it was sold. Your GSTIN is left off if it has not been entered.
- **Import → Customers / Suppliers**: same as products. *Check file* lists every problem with its line number; nothing is saved unless the whole file is clean. Marketing consent is never imported.
- **Purchasing → receiving**: for batch items enter the batch number from the pack (and the expiry date if the item expires). An expired batch cannot be received. For serial-numbered items (phones, with IMEI) type one serial number per line, as many as the quantity received. Duplicate serials, wrong IMEI check digits and a count that differs from the quantity are refused. A receipt cannot be reversed once any of its units has been sold, moved or written off.
- **UPI and two-step setup** now show a QR code as well as the text. Showing the UPI QR does not mean the customer paid; enter the reference only after the money arrives.

## Opening stock, forgotten passwords and working offline
- **Import → Opening stock**: choose the location, then a CSV with `sku` and `unitcost` (required) plus `quantity`; for batch items `batchno`, `expirydate` (YYYY-MM-DD) and optionally `mfgdate`; for serial items `serials` (several separated by semicolons; the quantity is the number of serials). Press Check file, fix any listed lines, then Import. Nothing is saved if any line has a problem. An item that already has stock history at that location is refused, because opening stock is loaded once; use a stock adjustment afterwards. Customer and supplier balances and sales history cannot be imported.
- **Forgot password**: if the owner has switched on email (see DEPLOYMENT) and your account has an email address, the sign-in screen shows "Forgot password?". The emailed link works once and lasts 30 minutes. If email is not switched on, ask the owner to reset it from Users.
- **Offline**: the app screen reopens without a connection, and a signed-in till comes back after a reload. Items still need the server to be found, so scan items while online; a sale completed while the connection drops is kept on the device and sent when you press "Send now" or the connection returns.
