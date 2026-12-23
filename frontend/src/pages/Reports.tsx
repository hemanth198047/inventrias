import { useState } from 'react';
import { download, get, post } from '../api/client';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, useAsync, when } from '../components/ui';

interface Rep { id: string; name: string; kind: string; frequency: string; recipients?: string; nextRunAt?: string; lastRunAt?: string; active: boolean; }
interface Run { id: string; startedAt: string; status: string; rowCount: number; error?: string; }

export default function ReportsPage() {
  const { can } = useAuth();
  const list = useAsync(() => get<Rep[]>('/api/reports/scheduled'), []);
  const [open, setOpen] = useState(''); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const [v, setV] = useState({ name: '', kind: 'SALES_SUMMARY', frequency: 'DAILY', recipients: '' });
  const runs = useAsync(async () => (open ? get<Run[]>(`/api/reports/scheduled/${open}/runs`) : []), [open]);
  async function act(fn: () => Promise<unknown>, done: string) { setErr(''); setOk(''); try { await fn(); setOk(done); list.reload(); runs.reload(); } catch (x) { setErr(errText(x)); } }
  return (<>
    <h1>Reports</h1>
    <Notice kind="info">Reports are CSV files you can download. Emailing them to recipients goes through the message queue, which is sandbox-only in this build: nothing is actually sent.</Notice>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    {can('report.manage') && <Card title="New scheduled report"><form onSubmit={(e) => { e.preventDefault(); void act(async () => { await post('/api/reports/scheduled', { name: v.name.trim(), kind: v.kind, frequency: v.frequency, recipients: v.recipients.trim() || undefined }); setV({ ...v, name: '' }); }, 'Report scheduled.'); }}>
      <div className="row"><Field label="Name"><input value={v.name} onChange={(e) => setV({ ...v, name: e.target.value })} required /></Field>
        <Field label="Report"><select value={v.kind} onChange={(e) => setV({ ...v, kind: e.target.value })}><option value="SALES_SUMMARY">Sales summary</option><option value="STOCK_VALUATION">Stock valuation</option><option value="LOW_STOCK">Low stock</option></select></Field>
        <Field label="How often"><select value={v.frequency} onChange={(e) => setV({ ...v, frequency: e.target.value })}><option value="DAILY">Daily</option><option value="WEEKLY">Weekly</option><option value="MONTHLY">Monthly</option></select></Field>
        <Field label="Email to (optional)" hint="Separate with commas"><input value={v.recipients} onChange={(e) => setV({ ...v, recipients: e.target.value })} /></Field><button className="primary">Schedule</button></div></form></Card>}
    <Card title="Scheduled reports"><DataState s={list}>{(r) => <Table head={['Name', 'Report', 'Frequency', 'Next run', 'Last run', 'Status', '']} rows={r.map((x) => [x.name, x.kind, x.frequency, when(x.nextRunAt), when(x.lastRunAt), x.active ? 'on' : 'paused',
      <span key="a"><button onClick={() => setOpen(x.id)}>Runs</button>{can('report.manage') && <> <button onClick={() => void act(() => post(`/api/reports/scheduled/${x.id}/run`), 'Report generated.')}>Run now</button> <button onClick={() => void act(() => post(`/api/reports/scheduled/${x.id}/${x.active ? 'pause' : 'resume'}`), x.active ? 'Paused.' : 'Resumed.')}>{x.active ? 'Pause' : 'Resume'}</button></>}</span>])} empty="No scheduled reports." />}</DataState></Card>
    {open && <Card title="Runs"><DataState s={runs}>{(r) => <Table head={['When', 'Status', 'Rows', '']} rows={r.map((x) => [when(x.startedAt), x.error ? `${x.status}: ${x.error}` : x.status, x.rowCount, x.status === 'OK' ? <button key="d" onClick={() => void download(`/api/reports/runs/${x.id}/csv`, `report-${x.id.slice(0, 8)}.csv`).catch((e) => setErr(errText(e)))}>Download CSV</button> : ''])} empty="Not run yet." />}</DataState></Card>}
  </>);
}
