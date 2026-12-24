// Browser smoke test: signs in, opens every screen the owner can see, then does one real sale and closes the till.
// It talks to a RUNNING app and never touches production data unless you point it at one - use a demo or throwaway database.
//
//   E2E_BASE_URL         default http://127.0.0.1:5173 (Vite) or http://localhost:8080 (packaged app)
//   E2E_OWNER_USER       default owner
//   E2E_OWNER_PASSWORD   required
//   CHROME_PATH          path to Chrome/Chromium if it is not found automatically
//
// Exit code 0 = every check passed; 1 = something failed (the failing step is printed).
import { chromium } from 'playwright-core';
import { existsSync } from 'node:fs';

const BASE = process.env.E2E_BASE_URL ?? 'http://127.0.0.1:5173';
const USER = process.env.E2E_OWNER_USER ?? 'owner';
const PASSWORD = process.env.E2E_OWNER_PASSWORD;
if (!PASSWORD) { console.error('Set E2E_OWNER_PASSWORD (the owner password of the app under test).'); process.exit(2); }
const CHROME = process.env.CHROME_PATH ?? ['/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'].find(existsSync);
if (!CHROME) { console.error('Chrome not found. Set CHROME_PATH.'); process.exit(2); }

const suffix = Date.now().toString().slice(-7);
let passed = 0;
const failures = [];
async function step(name, fn) {
  try { await fn(); passed++; console.log('  ok  ', name); }
  catch (e) {
    failures.push(name); console.log('  FAIL', name, '\n       ', String(e.message).split('\n')[0]);
    if (process.env.E2E_SCREENSHOTS) await page.screenshot({ path: `${process.env.E2E_SCREENSHOTS}/fail-${failures.length}.png`, fullPage: true }).catch(() => {});
    const shown = await page.locator('.notice').allInnerTexts().catch(() => []);
    if (shown.length) console.log('        on screen:', shown.join(' | ').replace(/\s+/g, ' '));
  }
}
const ok = (c, msg) => { if (!c) throw new Error(msg); };

const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] });
const page = await (await browser.newContext({ viewport: { width: 1280, height: 1000 } })).newPage();
const serverErrors = [];
page.on('response', (r) => { if (r.url().includes('/api/') && r.status() >= 500) serverErrors.push(`${r.status()} ${r.url()}`); });
const pageErrors = [];
page.on('pageerror', (e) => pageErrors.push(e.message));

const csrf = async () => (await page.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? '';
const api = async (method, path, data) => {
  const r = await page.request.fetch(BASE + path, { method, data: data === undefined ? undefined : JSON.stringify(data), headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await csrf() } });
  const text = await r.text(); let body; try { body = JSON.parse(text); } catch { body = text; }
  if (!r.ok()) throw new Error(`${method} ${path} -> ${r.status()} ${typeof body === 'string' ? body : body.detail ?? ''}`);
  return body;
};

console.log(`Smoke test against ${BASE}`);
await step('sign in as owner', async () => {
  await page.goto(BASE);
  await page.fill('input[autocomplete=username]', USER); await page.fill('input[type=password]', PASSWORD); await page.click('button.primary');
  await page.waitForSelector('nav', { timeout: 15000 });
});

await step('every menu entry opens without an error message or server error', async () => {
  const links = await page.$$eval('nav a', (as) => as.map((a) => [a.textContent.trim(), a.getAttribute('href')]));
  ok(links.length >= 8, `only ${links.length} menu entries visible`);
  for (const [label, href] of links) {
    await page.goto(BASE + href); await page.waitForSelector('h1', { timeout: 10000 });
    await page.waitForTimeout(400);
    const bad = await page.$$('.notice.error');
    ok(bad.length === 0, `${label} (${href}) shows an error: ${await bad[0]?.innerText()}`);
  }
});

let loc, till, sku;
await step('set up a till, an open shift and a sellable item through the API', async () => {
  const locs = await api('GET', '/api/locations'); loc = (locs.find((l) => l.name === 'Main Store') ?? locs[0]).id;
  const t = await api('POST', '/api/sales/tills', { locationId: loc, code: 'E' + suffix, name: 'Smoke till' }); till = t.id;
  await api('POST', '/api/sales/shifts', { tillId: till, openingFloat: '500.00' });
  sku = 'SMK-' + suffix;
  const taxClassId = (await api('GET', '/api/catalogue/tax-classes'))[0]?.id;
  ok(taxClassId, 'no tax class exists to sell the item under');
  const p = await api('POST', '/api/catalogue/products', { name: 'Smoke item ' + suffix, itemType: 'NON_STOCKED', trackingMode: 'NONE', baseUom: 'PCS', taxClassId, variants: [{ sku, standardMrp: '100', standardSellingPrice: '100', isDefault: true, barcodes: [{ origin: 'INTERNAL_GENERATED', symbology: 'EAN13', primary: true }] }] });
  await api('POST', `/api/catalogue/products/${p.id}/lifecycle`, { to: 'ACTIVE', version: p.version });
});

await step('sell one item for exact cash and see the invoice', async () => {
  await page.goto(BASE + '/pos'); await page.waitForSelector('text=Till');
  await page.waitForSelector('select >> nth=1 >> option >> nth=1', { state: 'attached' });   // the page has applied its default location
  await page.locator('select').nth(0).selectOption(loc);
  await page.waitForSelector(`option:has-text("E${suffix}")`, { state: 'attached' });
  await page.locator('select').nth(1).selectOption({ label: `E${suffix} (open)` });
  await page.locator('form:has-text("Scan barcode") input').fill(sku); await page.click('form:has-text("Scan barcode") button');
  await page.waitForSelector(`td:has-text("${sku}")`);
  ok((await page.innerText('.total')).includes('100.00'), 'total is not ₹100.00');
  await page.click('text=Exact cash'); await page.click('button:has-text("Complete sale")');
  await page.waitForSelector('text=Invoice INV', { timeout: 10000 });
  await page.click('text=Next customer');
});

await step('connection lost mid-sale: the sale is saved on the device, then billed once online', async () => {
  await page.locator('form:has-text("Scan barcode") input').fill(sku); await page.click('form:has-text("Scan barcode") button');
  await page.waitForSelector(`td:has-text("${sku}")`);
  await page.context().setOffline(true);
  await page.click('text=Exact cash'); await page.click('button:has-text("Complete sale")');
  await page.waitForSelector('text=saved on this device', { timeout: 10000 });
  await page.waitForSelector('text=1 sale(s) waiting');
  await page.context().setOffline(false);
  await page.click('button:has-text("Send now")');
  await page.waitForSelector('text=1 billed', { timeout: 15000 });
});

await step('close the shift blind with the right cash count', async () => {
  await page.click('button:has-text("Close shift")');
  await page.locator('label.field:has-text("Cash counted") input').fill('700');   // 500 float + two 100 cash sales
  await page.click('button.primary:has-text("Close shift")'); await page.waitForSelector('text=Shift closed');
});

await step('a customers CSV with a bad row is rejected and nothing is imported', async () => {
  await page.goto(BASE + '/import'); await page.click('button:has-text("Customers")');
  await page.setInputFiles('input[type=file]', { name: 'c.csv', mimeType: 'text/csv', buffer: Buffer.from(`name,phone\nGood ${suffix},+9199${suffix}\n,+9198${suffix}\n`) });
  await page.click('button:has-text("Check file")'); await page.waitForSelector('text=Name is missing');
  ok(await page.locator('button.primary:has-text("Import")').isDisabled(), 'import button should stay disabled while errors exist');
});

await step('the server reported no 5xx errors and the page threw no script errors', async () => {
  ok(serverErrors.length === 0, serverErrors.join('; ')); ok(pageErrors.length === 0, pageErrors.join('; '));
});

await browser.close();
console.log(`\n${passed} passed, ${failures.length} failed`);
process.exit(failures.length ? 1 : 0);
