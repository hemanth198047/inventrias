import { useEffect, useState, type ReactNode } from 'react';
import { ApiError, get } from '../api/client';
import { useAuth } from '../auth';
import { Card, Field, Notice, Table, errText } from '../components/ui';

interface Loc { id: string; code: string; name: string; }
interface Report { dryRun: boolean; rows: number; valid: number; imported: number; stockPosted?: number; units?: number; errors: { line: number; field: string; message: string }[]; notes: string[]; }

async function sendCsv(path: string, csv: string): Promise<Report> {
  if (!document.cookie.includes('XSRF-TOKEN=')) await fetch('/api/auth/csrf', { credentials: 'same-origin' });
  const token = decodeURIComponent((document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN=')) ?? '').slice(11));
  const res = await fetch(path, { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'text/csv', 'X-XSRF-TOKEN': token, Accept: 'application/json' }, body: csv });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new ApiError(res.status, (data as { detail?: string }).detail ?? `Import failed (${res.status})`);
  return data as Report;
}

type Kind = 'products' | 'customers' | 'suppliers' | 'opening-stock';
const KINDS: { kind: Kind; label: string; perm: string; help: ReactNode }[] = [
  { kind: 'products', label: 'Products', perm: 'catalogue.write', help: <>Columns: <code>name, sku</code> (required), then optionally <code>category, uom, tracking, hsn, taxclass, mrp, cost, price, barcode, openingqty</code>. Opening stock is for items without batch or serial numbers.</> },
  { kind: 'customers', label: 'Customers', perm: 'customer.manage', help: <>Columns: <code>name</code> (required), then optionally <code>phone, email, gstin, statecode, address, creditlimit</code>. Marketing consent is never imported; record it again with each customer. Credit limits need all-location access.</> },
  { kind: 'suppliers', label: 'Suppliers', perm: 'supplier.manage', help: <>Columns: <code>code, name, statecode</code> (required), then optionally <code>gstin, contact, phone, email, address, paymentdays</code>. The GSTIN format is checked, not its registration status.</> },
  { kind: 'opening-stock', label: 'Opening stock', perm: 'inventory.opening', help: <>One location at a time. Columns: <code>sku, unitcost</code> (required), then <code>quantity</code> (not needed for serial items), <code>batchno, mfgdate, expirydate</code> (dates as YYYY-MM-DD) for batch items, and <code>serials</code> for serial items (several serials separated by semicolons). An item that already has stock at the location is refused: opening stock is loaded once.</> },
];

export default function ImportPage() {
  const { can } = useAuth();
  const allowed = KINDS.filter((k) => can(k.perm));
  const [kind, setKind] = useState<Kind>(allowed[0]?.kind ?? 'products');
  const cur = KINDS.find((k) => k.kind === kind)!;
  const [locs, setLocs] = useState<Loc[] | null>(null);
  const [loc, setLoc] = useState(''); const [csv, setCsv] = useState(''); const [fileName, setFileName] = useState('');
  const [activate, setActivate] = useState(false); const [report, setReport] = useState<Report | null>(null); const [err, setErr] = useState(''); const [busy, setBusy] = useState(false);
  useEffect(() => { get<Loc[]>('/api/locations').then(setLocs).catch((e) => setErr(errText(e))); }, []);
  const url = (dry: boolean) => kind === 'products' ? `/api/migration/products?dryRun=${dry}&activate=${activate}${loc ? `&locationId=${loc}` : ''}` : kind === 'opening-stock' ? `/api/migration/opening-stock?dryRun=${dry}&locationId=${loc}` : `/api/migration/${kind}?dryRun=${dry}`;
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
    {report && <Card title={report.dryRun ? 'Check result' : 'Import result'}>
      <p>{report.rows} rows · {report.valid} valid · {report.imported} imported{report.stockPosted !== undefined ? ` · ${report.stockPosted} opening stock entries` : ''}{report.units ? ` · ${report.units} units` : ''}</p>
      {report.notes.map((n) => <p key={n} className="muted">{n}</p>)}
      {report.errors.length > 0 && <Table head={['Line', 'Column', 'Problem']} rows={report.errors.map((e) => [e.line, e.field || '—', e.message])} />}
    </Card>}
  </>);
}
