# Verification checklists (things only a person with the real equipment can check)
These are the checks that cannot be done from the build environment. Each has exact steps and what a pass looks like. Record the result and the date in `docs/TESTING.md` when you have done it. Until then these items stay listed as **not verified**.

## 1. Docker (about 10 minutes plus downloads)
Needs Docker with Compose and internet access.
- Linux/macOS: `scripts/verify-docker.sh`. Windows: `scripts\verify-docker.bat`.
- It builds both images, starts a throwaway stack with throwaway passwords, checks the app page, deep links, that the actuator is not exposed, security headers, that the owner can sign in, and that the backend container reports healthy, then deletes the stack and its data. It does not touch your `.env` or your data.
- **Pass:** every line says PASS and the script exits 0. **Fail:** it prints the last backend log lines.
- Not covered by that script, check by hand: set a real `.env`, run `scripts/start.sh` (or `scripts\start.bat`), sign in at http://localhost:8080, make a sale, run `scripts/backup.sh`, run `scripts/verify-backup.sh` on the file, and `scripts/stop.sh`; start again and confirm the sale is still there.

## 2. Windows scripts
On Windows 10/11 with Docker Desktop:
1. `copy .env.example .env`, set `POSTGRES_PASSWORD` and `BOOTSTRAP_OWNER_PASSWORD`.
2. Double-click or run `scripts\start.bat`. **Pass:** it prints "Started" and http://localhost:8080 loads.
3. `scripts\stop.bat`. **Pass:** containers stop; run start again and the data is still there.
4. Run `scripts\verify-docker.bat` (section 1).
Report any line in a script that errors; they were written and reviewed but never run on Windows.

## 3. Phone, tablet and PWA (needs HTTPS in front of the app)
Serve the app over HTTPS (reverse proxy), set `COOKIE_SECURE=true`.
- **Android Chrome:** open the site, menu → Install app (or "Add to Home screen"). **Pass:** an icon appears, it opens full-screen without browser bars, and sign-in works.
- **iPhone Safari:** Share → Add to Home Screen. **Pass:** icon appears (the 192 px PNG), opens standalone.
- **Offline:** open the Counter, then turn on airplane mode. Reload. **Pass:** the Counter screen still opens (items cannot be looked up offline). Complete a sale that was already scanned, see it queued, turn the network on, press "Send now". **Pass:** the sale appears in invoices exactly once.
- **Sign out clears the cached menu:** sign out, airplane mode, reload. **Pass:** you see Sign in, not the menu.
- Barcode scanning with the phone camera is **not** built; a Bluetooth/USB scanner that types into the field is what is supported.

## 4. Receipt printer
Try the printer(s) you will actually use.
1. Counter → complete a sale → Print receipt. Choose the printer; set paper size to 80 mm (thermal) or A4; margins "None"/"Default"; scale 100%.
2. **Pass:** only the invoice prints (no menu or buttons), lines are not cut off at 42 characters, the GSTIN, HSN and totals are readable, the paper feeds or cuts at the end.
3. Print a long product name and a sale with 20+ lines. **Pass:** wraps cleanly, no lost lines.
4. There is no direct ESC/POS driver: printing is through the browser, so the printer must have an operating-system driver. Cash-drawer kick and label printers are not covered here (labels print as a browser page).
Write down the printer model and what you had to change.

## 5. GST and invoice review
Give `docs/GST_REVIEW_PACKAGE.md` and one sample printed invoice, credit note and register CSV to your accountant. Record their answers to the questions listed there. Do not rely on the invoice layout for filings until they have answered.

## 6. Before real use
Change every demo/test password; set `MFA_ENCRYPTION_KEY` and keep a copy somewhere safe; turn on two-step sign-in for the owner; take a backup and restore it into a test database once; load opening stock and balances on a copy first; count a few items by hand against the loaded stock.
