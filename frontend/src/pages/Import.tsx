import { useState } from 'react';
import { ApiError, get } from '../api/client';
import { Card, Field, Notice, Table, errText } from '../components/ui';

interface Loc { id: string; code: string; name: string; }
interface Report { dryRun: boolean; rows: number; valid: number; imported: number; stockPosted: number; errors: { line: number; field: string; message: string }[]; notes: string[]; }

async function sendCsv(path: string, csv: string): Promise<Report> {
  if (!document.cookie.includes('XSRF-TOKEN=')) await fetch('/api/auth/csrf', { credentials: 'same-origin' });
  const token = decodeURIComponent((document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN=')) ?? '').slice(11));
  const res = await fetch(path, { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'text/csv', 'X-XSRF-TOKEN': token, Accept: 'application/json' }, body: csv });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new ApiError(res.status, (data as { detail?: string }).detail ?? `Import failed (${res.status})`);
  return data as Report;
}

export default function ImportPage() {
  const [locs, setLocs] = useState<Loc[] | null>(null);
  const [loc, setLoc] = useState(''); const [csv, setCsv] = useState(''); const [fileName, setFileName] = useState('');
  const [activate, setActivate] = useState(false); const [report, setReport] = useState<Report | null>(null); const [err, setErr] = useState(''); const [busy, setBusy] = useState(false);
  if (locs === null) { get<Loc[]>('/api/locations').then(setLocs).catch((e) => setErr(errText(e))); }
  const url = (dry: boolean) => `/api/migration/products?dryRun=${dry}&activate=${activate}${loc ? `&locationId=${loc}` : ''}`;
  async function run(dry: boolean) { setErr(''); setBusy(true); try { setReport(await sendCsv(url(dry), csv)); } catch (e) { setErr(errText(e)); } setBusy(false); }
  async function pick(f: File | undefined) { if (!f) return; setFileName(f.name); setCsv(await f.text()); setReport(null); }
  const checked = report && report.dryRun && report.errors.length === 0;
  return (<>
    <h1>Import products</h1>
    <Notice kind="info">Prepare a CSV from your old system with a header row. Columns: <code>name, sku</code> (required), then optionally <code>category, uom, tracking, hsn, taxclass, mrp, cost, price, barcode, openingqty</code>. The file is checked first and nothing is saved until you confirm. Opening stock is for items without batch or serial numbers.</Notice>
    {err && <Notice kind="error">{err}</Notice>}
    <Card>
      <div className="row">
        <Field label="CSV file"><input type="file" accept=".csv,text/csv" onChange={(e) => void pick(e.target.files?.[0])} /></Field>
        <Field label="Location for opening stock"><select value={loc} onChange={(e) => setLoc(e.target.value)}><option value="">Not needed</option>{locs?.map((l) => <option key={l.id} value={l.id}>{l.code} – {l.name}</option>)}</select></Field>
        <label><input type="checkbox" checked={activate} onChange={(e) => setActivate(e.target.checked)} /> Make items sellable right away</label>
      </div>
      <div className="row">
        <button disabled={!csv || busy} onClick={() => void run(true)}>Check file</button>
        <button className="primary" disabled={!checked || busy} onClick={() => void run(false)}>Import {report?.valid ?? 0} items</button>
        {fileName && <span className="muted">{fileName}</span>}
      </div>
    </Card>
    {report && <Card title={report.dryRun ? 'Check result' : 'Import result'}>
      <p>{report.rows} rows · {report.valid} valid · {report.imported} imported · {report.stockPosted} opening stock entries</p>
      {report.notes.map((n) => <p key={n} className="muted">{n}</p>)}
      {report.errors.length > 0 && <Table head={['Line', 'Column', 'Problem']} rows={report.errors.map((e) => [e.line, e.field || '—', e.message])} />}
    </Card>}
  </>);
}
