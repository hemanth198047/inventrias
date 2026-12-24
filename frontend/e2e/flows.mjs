// Browser test for the data-migration and restaurant flows: customer-balance import, sales-history import and archive view,
// table split, bill tabs and moving a bill to another table. Needs a RUNNING app started with RETAIL_FEATURES_RESTAURANT=true
// and demo data (location code MAIN). Same variables as smoke.mjs. It creates its own records and does not clean up: use a throwaway database.
import { chromium } from 'playwright-core';
import { existsSync, writeFileSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const BASE = process.env.E2E_BASE_URL ?? 'http://127.0.0.1:5173';
const USER = process.env.E2E_OWNER_USER ?? 'owner';
const PASSWORD = process.env.E2E_OWNER_PASSWORD;
if (!PASSWORD) { console.error('Set E2E_OWNER_PASSWORD.'); process.exit(2); }
const CHROME = process.env.CHROME_PATH ?? ['/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'].find(existsSync);
if (!CHROME) { console.error('Chrome not found. Set CHROME_PATH.'); process.exit(2); }

const ts = Date.now().toString().slice(-6);
const dir = mkdtempSync(join(tmpdir(), 'flows-'));
let passed = 0; const failures = [];
const ok = (c, m) => { if (!c) throw new Error(m); };
const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] });
const page = await (await browser.newContext({ viewport: { width: 1300, height: 1400 } })).newPage();
const bad = [];
page.on('pageerror', (e) => bad.push(e.message));
page.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 500) bad.push(`${r.status()} ${r.url()}`); });
async function step(name, fn) {
  try { await fn(); passed++; console.log('  ok  ', name); } catch (e) { failures.push(name); console.log('  FAIL', name, '\n       ', String(e.message).split('\n')[0]); }
}
const csrf = async () => (await page.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? '';
const api = async (method, path, data) => {
  const r = await page.request.fetch(BASE + path, { method, data: data === undefined ? undefined : JSON.stringify(data), headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await csrf() } });
  const t = await r.text(); const b = t ? JSON.parse(t) : null;
  if (!r.ok()) throw new Error(`${method} ${path} -> ${r.status()} ${b?.detail ?? ''}`);
  return b;
};
const csv = (name, text) => { const p = join(dir, name); writeFileSync(p, text); return p; };

console.log(`Flows test against ${BASE}`);
await step('sign in as owner', async () => {
  await page.goto(BASE); await page.fill('input[autocomplete=username]', USER); await page.fill('input[type=password]', PASSWORD); await page.click('button.primary');
  await page.waitForSelector('nav', { timeout: 15000 });
});
await step('Import page shows all eight tabs', async () => {
  await page.goto(BASE + '/import'); await page.waitForSelector('h1');
  for (const t of ['Products', 'Customers', 'Suppliers', 'Opening stock', 'Customer balances', 'Supplier balances', 'Points & store credit', 'Sales history'])
    ok(await page.locator(`button:has-text("${t}")`).count() > 0, `tab ${t} missing`);
});
await step('customer opening balance: check, then import, then it shows as owed', async () => {
  const phone = `+9198${ts}00`;
  const c = await api('POST', '/api/sales/customers', { name: `Flow Customer ${ts}`, phone });
  await page.click('button:has-text("Customer balances")');
  await page.setInputFiles('input[type=file]', csv('bal.csv', `phone,balance\n${phone},2500\n`));
  await page.click('text=Check file'); await page.waitForSelector('text=Check result');
  await page.click('button.primary:has-text("Import")'); await page.waitForSelector('text=Import result');
  const dues = await api('GET', `/api/sales/customers/${c.id}`);
  ok(JSON.stringify(dues).includes('2500'), 'balance 2500 not found on the customer');
});
await step('sales history: import shows in archive with monthly totals; a repeat is refused', async () => {
  await page.click('button:has-text("Sales history")');
  const file = csv('hist.csv', `invoiceno,date,total,customername\nFL-${ts}-1,2026-02-01,1200,Asha\nFL-${ts}-2,2026-02-03,800,Ravi\n`);
  await page.setInputFiles('input[type=file]', file);
  await page.click('text=Check file'); await page.waitForSelector('text=Check result');
  await page.click('button.primary:has-text("Import")'); await page.waitForSelector('text=Import result');
  await page.waitForFunction((n) => { const t = document.querySelector('main').innerText; return t.includes(n) && t.includes('2026-02'); }, `FL-${ts}-1`, { timeout: 8000 });
  await page.setInputFiles('input[type=file]', file); await page.click('text=Check file'); await page.waitForSelector('text=already loaded');
});

const locs = await api('GET', '/api/locations'); const main = locs.find((l) => l.code === 'MAIN');
let t1, t2, o;
await step('restaurant: split a table into two bills', async () => {
  ok(main, 'no MAIN location');
  t1 = await api('POST', '/api/restaurant/tables', { locationId: main.id, code: `FA${ts.slice(-4)}`, seats: 4 });
  t2 = await api('POST', '/api/restaurant/tables', { locationId: main.id, code: `FB${ts.slice(-4)}`, seats: 4 });
  const tax = (await api('GET', '/api/catalogue/tax-classes'))[0].id;
  const item = async (sku, price) => {
    const pr = await api('POST', '/api/catalogue/products', { name: sku, itemType: 'NON_STOCKED', trackingMode: 'NONE', baseUom: 'PCS', taxClassId: tax, variants: [{ sku, standardMrp: price, standardSellingPrice: price, isDefault: true }] });
    await api('POST', `/api/catalogue/products/${pr.id}/lifecycle`, { to: 'ACTIVE', version: pr.version }); return pr.variants[0].id;
  };
  const v1 = await item(`FLT${ts}`, 100), v2 = await item(`FLV${ts}`, 200);
  o = await api('POST', '/api/restaurant/orders', { tableId: t1.id });
  await api('POST', `/api/restaurant/orders/${o.id}/lines`, { variantId: v1, quantity: 2 });
  await api('POST', `/api/restaurant/orders/${o.id}/lines`, { variantId: v2, quantity: 1 });
  await page.goto(BASE + '/tables'); await page.waitForSelector('select');
  await page.selectOption('select', { label: main.name });
  await page.click(`button:has-text("FA${ts.slice(-4)}")`); await page.waitForSelector('summary');
  await page.click('summary'); await page.fill(`input[aria-label^="Move quantity of FLT"]`, '1');
  await page.click('button:has-text("Split off")'); await page.waitForSelector('text=Moved 1 item');
});
await step('table shows two bills and Bill 2 holds the split item', async () => {
  await page.waitForSelector(`button:has-text("FA${ts.slice(-4)}"):has-text("2 bills")`, { timeout: 8000 });
  await page.click('button:has-text("Bill 2")');
  await page.waitForFunction((s) => document.querySelector('main').innerText.includes(s), `FLT${ts}`, { timeout: 8000 });
});
await step('move a bill to another table', async () => {
  await page.locator('select').last().selectOption({ label: `Table FB${ts.slice(-4)}` });
  await page.click('button:has-text("Move order")'); await page.waitForSelector('text=Order is now on table');
});
let invCust, invNo, tillShift;
await step('invoices: a credit sale is found by customer name and opens as a full invoice', async () => {
  const tax = (await api('GET', '/api/catalogue/tax-classes'))[0].id;
  const sku = `INVQ${ts}`;
  const pr = await api('POST', '/api/catalogue/products', { name: sku, itemType: 'NON_STOCKED', trackingMode: 'NONE', baseUom: 'PCS', taxClassId: tax, hsnSac: '1006', variants: [{ sku, standardMrp: 100, standardSellingPrice: 100, isDefault: true }] });
  await api('POST', `/api/catalogue/products/${pr.id}/lifecycle`, { to: 'ACTIVE', version: pr.version });
  const till = await api('POST', '/api/sales/tills', { locationId: main.id, code: `IV${ts.slice(-5)}`, name: 'Invoice flow till' });
  const sh = await api('POST', '/api/sales/shifts', { tillId: till.id, openingFloat: 0 }); tillShift = sh.id;
  invCust = await api('POST', '/api/sales/customers', { name: `Quokka Stores ${ts}`, phone: `+9198${ts}77`, creditLimit: 5000, address: '9 Test Street, Bengaluru' });
  const sale = await api('POST', '/api/sales/invoices', { shiftId: sh.id, customerId: invCust.id, lines: [{ variantId: pr.variants[0].id, quantity: 3 }], payments: [{ method: 'CREDIT', amount: 300 }] });
  invNo = sale.invoiceNo;
  await page.goto(BASE + '/invoices'); await page.waitForSelector('h1');
  await page.fill('input[placeholder="INV/26-27/000075"]', `Quokka Stores ${ts}`); await page.click('button:has-text("Search")');
  await page.waitForSelector(`button[aria-label="Open ${invNo}"]`); await page.click(`button[aria-label="Open ${invNo}"]`);
  await page.waitForSelector('text=Bill to');
  const t = await page.innerText('main');
  for (const needle of [invNo, `Quokka Stores ${ts}`, '9 Test Street, Bengaluru', 'HSN/SAC', 'Three hundred rupees only', 'On credit', 'left on credit'])
    ok(t.includes(needle), `invoice sheet is missing "${needle}"`);
});
await step('invoices: collect part of the dues in cash and see the balance fall', async () => {
  await page.fill('input[placeholder="300"]', '120');
  await page.locator('select').filter({ hasText: 'Choose' }).last().selectOption({ index: 1 });
  await page.click('button:has-text("Record payment")'); await page.waitForSelector('text=recorded for');
  await page.waitForFunction(() => document.querySelector('main').innerText.includes('owes') && document.querySelector('main').innerText.includes('180.00'), null, { timeout: 8000 });
});
await step('invoices: the 80 mm copy shows the till layout', async () => {
  await page.evaluate(() => { window.print = () => {}; });
  await page.click('button:has-text("Print 80 mm copy")'); await page.waitForSelector(`pre[aria-label="Till copy of ${invNo}"]`);
});
await step('no page errors or server errors during the run', async () => { ok(bad.length === 0, bad.join(' | ')); });

await browser.close();
console.log(`\n${passed} passed, ${failures.length} failed`);
process.exit(failures.length ? 1 : 0);
