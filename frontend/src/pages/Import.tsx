import { useEffect, useState, type ReactNode } from 'react';
import { ApiError, get } from '../api/client';
import { useAuth } from '../auth';
import { Card, Field, Notice, Table, errText } from '../components/ui';

interface Loc { id: string; code: string; name: string; }
interface Report { dryRun: boolean; rows: number; valid: number; imported: number; stockPosted?: number; units?: number; total?: number; points?: number; storeCredit?: number; errors: { line: number; field: string; message: string }[]; notes: string[]; }

async function sendCsv(path: string, csv: string): Promise<Report> {
  if (!document.cookie.includes('XSRF-TOKEN=')) await fetch('/api/auth/csrf', { credentials: 'same-origin' });
  const token = decodeURIComponent((document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN=')) ?? '').slice(11));
  const res = await fetch(path, { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'text/csv', 'X-XSRF-TOKEN': token, Accept: 'application/json' }, body: csv });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new ApiError(res.status, (data as { detail?: string }).detail ?? `Import failed (${res.status})`);
  return data as Report;
}

type Kind = 'products' | 'customers' | 'suppliers' | 'opening-stock' | 'customer-balances' | 'supplier-balances' | 'sales-history' | 'loyalty-balances';
const KINDS: { kind: Kind; label: string; perm: string; help: ReactNode }[] = [
  { kind: 'products', label: 'Products', perm: 'catalogue.write', help: <>Columns: <code>name, sku</code> (required), then optionally <code>category, uom, tracking, hsn, taxclass, mrp, cost, price, barcode, openingqty</code>. Opening stock is for items without batch or serial numbers.</> },
  { kind: 'customers', label: 'Customers', perm: 'customer.manage', help: <>Columns: <code>name</code> (required), then optionally <code>phone, email, gstin, statecode, address, creditlimit</code>. Marketing consent is never imported; record it again with each customer. Credit limits need all-location access.</> },
  { kind: 'suppliers', label: 'Suppliers', perm: 'supplier.manage', help: <>Columns: <code>code, name, statecode</code> (required), then optionally <code>gstin, contact, phone, email, address, paymentdays</code>. The GSTIN format is checked, not its registration status.</> },
  { kind: 'opening-stock', label: 'Opening stock', perm: 'inventory.opening', help: <>One location at a time. Columns: <code>sku, unitcost</code> (required), then <code>quantity</code> (not needed for serial items), <code>batchno, mfgdate, expirydate</code> (dates as YYYY-MM-DD) for batch items, and <code>serials</code> for serial items (several serials separated by semicolons). An item that already has stock at the location is refused: opening stock is loaded once.</> },
  { kind: 'customer-balances', label: 'Customer balances', perm: 'accounting.post', help: <>What customers owe today. Columns: <code>phone, balance</code> (both required; the customer must already exist, matched by phone). Each balance is booked as money owed to you against opening-balance equity. Loaded once per customer.</> },
  { kind: 'supplier-balances', label: 'Supplier balances', perm: 'accounting.post', help: <>What you owe suppliers today. Columns: <code>code, balance</code> (required; the supplier must already exist), optionally <code>duedate</code> (YYYY-MM-DD; otherwise the supplier's payment terms). Each becomes an open bill "OPENING-code" with no GST, which you pay like any bill. Loaded once per supplier.</> },
  { kind: 'loyalty-balances', label: 'Points & store credit', perm: 'loyalty.manage', help: <>Customers' loyalty points and store credit today. Columns: <code>phone</code> (required; the customer must already exist) and <code>points</code> (whole number) and/or <code>storecredit</code> (rupees, 2 decimals). Points go into the loyalty ledger; store credit is booked as money you owe the customer, against opening-balance equity, and can be spent at the till straight away. Each is loaded once per customer. Needs accounting and loyalty permissions.</> },
  { kind: 'sales-history', label: 'Sales history', perm: 'accounting.post', help: <>An archive of old invoices for look-up and totals only. Columns: <code>invoiceno, date, total</code> (required), optionally <code>taxable, tax, customername, customerphone, paymentmethod</code> (CASH, UPI, CARD, CREDIT, OTHER), <code>location</code> (a location code). These are not sales of this system: they do not change stock, the books, the GST register or returns.</> },
];

function HistoryView() {
  const [q, setQ] = useState(''); const [rows, setRows] = useState<{ invoiceNo: string; soldOn: string; customerName?: string; total: number; paymentMethod?: string }[]>([]);
  const [months, setMonths] = useState<{ month: string; invoices: number; total: number }[]>([]); const [err, setErr] = useState('');
  useEffect(() => { get<typeof months>('/api/migration/sales-history/monthly').then(setMonths).catch((e) => setErr(errText(e))); }, []);
  useEffect(() => { const t = setTimeout(() => { get<typeof rows>(`/api/migration/sales-history?limit=25&q=${encodeURIComponent(q)}`).then(setRows).catch((e) => setErr(errText(e))); }, 250); return () => clearTimeout(t); }, [q]);
  return (<Card title="Imported invoices (archive)">
    {err && <Notice kind="error">{err}</Notice>}
    <Notice kind="info">Imported from the previous system. Not part of this system's books or GST register.</Notice>
    <Table head={['Month', 'Invoices', 'Total (₹)']} rows={months.map((m) => [m.month, m.invoices, m.total.toFixed(2)])} empty="Nothing imported yet." />
    <Field label="Search invoice, customer or phone"><input value={q} onChange={(e) => setQ(e.target.value)} /></Field>
    <Table head={['Invoice', 'Date', 'Customer', 'Paid by', 'Total (₹)']} rows={rows.map((r) => [r.invoiceNo, r.soldOn, r.customerName ?? '—', r.paymentMethod ?? '—', r.total.toFixed(2)])} empty="No matching invoices." />
  </Card>);
}

export default function ImportPage() {
  const { can } = useAuth();
  const allowed = KINDS.filter((k) => can(k.perm));
  const [kind, setKind] = useState<Kind>(allowed[0]?.kind ?? 'products');
  const cur = KINDS.find((k) => k.kind === kind)!;
  const [locs, setLocs] = useState<Loc[] | null>(null);
  const [loc, setLoc] = useState(''); const [csv, setCsv] = useState(''); const [fileName, setFileName] = useState('');
  const [asOf, setAsOf] = useState(() => new Date().toISOString().slice(0, 10)); const [activate, setActivate] = useState(false); const [report, setReport] = useState<Report | null>(null); const [err, setErr] = useState(''); const [busy, setBusy] = useState(false);
  useEffect(() => { get<Loc[]>('/api/locations').then(setLocs).catch((e) => setErr(errText(e))); }, []);
  const url = (dry: boolean) => kind === 'products' ? `/api/migration/products?dryRun=${dry}&activate=${activate}${loc ? `&locationId=${loc}` : ''}` : kind === 'sales-history' ? `/api/migration/sales-history?dryRun=${dry}` : kind === 'loyalty-balances' ? `/api/migration/loyalty-balances?dryRun=${dry}&asOf=${asOf}` : kind.endsWith('-balances') ? `/api/migration/balances/${kind.startsWith('customer') ? 'customers' : 'suppliers'}?dryRun=${dry}&asOf=${asOf}` : kind === 'opening-stock' ? `/api/migration/opening-stock?dryRun=${dry}&locationId=${loc}` : `/api/migration/${kind}?dryRun=${dry}`;
  function switchKind(k: Kind) { setKind(k); setCsv(''); setFileName(''); setReport(null); setErr(''); }
  async function run(dry: boolean) { setErr(''); setBusy(true); try { setReport(await sendCsv(url(dry), csv)); } catch (e) { setErr(errText(e)); } setBusy(false); }
  async function pick(f: File | undefined) { if (!f) return; setFileName(f.name); setCsv(await f.text()); setReport(null); }
  const checked = report && report.dryRun && report.errors.length === 0;
  return (<>
    <h1>Import data</h1>
    <div className="row">{allowed.map((k) => <button key={k.kind} className={k.kind === kind ? 'primary' : ''} onClick={() => switchKind(k.kind)}>{k.label}</button>)}</div>
    <Notice kind="info">Prepare a CSV from your old system with a header row. {cur.help} The file is checked first and nothing is saved until you confirm; if any row has a problem, none are saved.</Notice>
    {err && <Notice kind="error">{err}</Notice>}
    <Card>
      <div className="row">
        <Field label="CSV file"><input type="file" accept=".csv,text/csv" onChange={(e) => void pick(e.target.files?.[0])} /></Field>
        {kind.endsWith('-balances') && <Field label="Balances as of"><input type="date" value={asOf} max={new Date().toISOString().slice(0, 10)} onChange={(e) => setAsOf(e.target.value)} /></Field>}
        {kind === 'opening-stock' && <Field label="Location"><select value={loc} onChange={(e) => setLoc(e.target.value)}><option value="">Choose…</option>{locs?.map((l) => <option key={l.id} value={l.id}>{l.code} – {l.name}</option>)}</select></Field>}
        {kind === 'products' && <><Field label="Location for opening stock"><select value={loc} onChange={(e) => setLoc(e.target.value)}><option value="">Not needed</option>{locs?.map((l) => <option key={l.id} value={l.id}>{l.code} – {l.name}</option>)}</select></Field>
        <label><input type="checkbox" checked={activate} onChange={(e) => setActivate(e.target.checked)} /> Make items sellable right away</label></>}
      </div>
      <div className="row">
        <button disabled={!csv || busy || (kind === 'opening-stock' && !loc)} onClick={() => void run(true)}>Check file</button>
        <button className="primary" disabled={!checked || busy} onClick={() => void run(false)}>Import {report?.valid ?? 0} {cur.label.toLowerCase()}</button>
        {fileName && <span className="muted">{fileName}</span>}
      </div>
    </Card>
    {kind === 'sales-history' && <HistoryView key={report?.imported ?? 0} />}
    {report && <Card title={report.dryRun ? 'Check result' : 'Import result'}>
      <p>{report.rows} rows · {report.valid} valid · {report.imported} imported{report.stockPosted !== undefined ? ` · ${report.stockPosted} opening stock entries` : ''}{report.units ? ` · ${report.units} units` : ''}{report.points ? ` · ${report.points} points` : ''}{report.storeCredit ? ` · store credit ₹${report.storeCredit.toFixed(2)}` : ''}{report.total ? ` · total ₹${report.total}` : ''}</p>
      {report.notes.map((n) => <p key={n} className="muted">{n}</p>)}
      {report.errors.length > 0 && <Table head={['Line', 'Column', 'Problem']} rows={report.errors.map((e) => [e.line, e.field || '—', e.message])} />}
    </Card>}
  </>);
}
