import { useState } from 'react';
import { download, get, post } from '../api/client';
import { useAuth } from '../auth';
import { Card, DataState, Notice, Table, errText, money, qty, useAsync, when } from '../components/ui';

interface Conn { id: string; code: string; kind: string; provider: string; mode: string; secretEnv?: string; secretConfigured: boolean; active: boolean; notice?: string; }
interface Order { id: string; externalId: string; status: string; customerName?: string; receivedAt: string; lines: { sku: string; quantity: number; unitPrice: number }[]; }
interface Exc { id: string; clientSaleId: string; reason: string; status: string; resolution?: string; createdAt: string; }
interface Msg { id: string; channel: string; purpose: string; toAddress?: string; status: string; reason?: string; provider: string; createdAt: string; }

export default function AdminPage() {
  const { can } = useAuth();
  const [err, setErr] = useState('');
  const conns = useAsync(() => get<Conn[]>('/api/integrations/connections'), []);
  const orders = useAsync(() => get<Order[]>('/api/integrations/orders'), []);
  const exc = useAsync(() => can('offline.resolve') ? get<Exc[]>('/api/offline/exceptions?status=OPEN') : Promise.resolve([] as Exc[]), []);
  const msgs = useAsync(() => can('comms.read') ? get<Msg[]>('/api/comms/messages?limit=30') : Promise.resolve([] as Msg[]), []);
  async function run(fn: () => Promise<unknown>, reload: () => void) { setErr(''); try { await fn(); reload(); } catch (x) { setErr(errText(x)); } }
  return (<>
    <h1>Admin</h1>
    {err && <Notice kind="error">{err}</Notice>}
    <Card title="Integrations"><Notice kind="warn">Sandbox only. No live marketplace, payment or messaging connection exists in this build, and nothing here changes stock on any outside platform.</Notice>
      <DataState s={conns}>{(r) => <Table head={['Code', 'Kind', 'Provider', 'Mode', 'Secret', 'Active']} rows={r.map((c) => [c.code, c.kind, c.provider, <span className="tag" key="m">{c.mode}</span>, c.secretConfigured ? `set (${c.secretEnv})` : 'missing', c.active ? 'yes' : 'no'])} empty="No connections." />}</DataState></Card>
    <Card title="Channel orders waiting"><DataState s={orders}>{(r) => <Table head={['Order', 'Customer', 'Received', 'Lines', 'Status', '']} rows={r.map((o) => [o.externalId, o.customerName ?? '—', when(o.receivedAt), o.lines.map((l) => `${l.sku} ×${qty(l.quantity)}`).join(', '), <span className="tag" key="s">{o.status}</span>,
      o.status === 'NEEDS_ATTENTION' || o.status === 'NEW' ? <span key="a"><button onClick={() => void run(() => post(`/api/integrations/orders/${o.id}/accept`), orders.reload)}>Accept</button> <button onClick={() => { const reason = window.prompt('Reason for rejecting?'); if (reason) void run(() => post(`/api/integrations/orders/${o.id}/reject`, { reason }), orders.reload); }}>Reject</button></span> : ''])} empty="No channel orders." />}</DataState></Card>
    {can('offline.resolve') && <Card title="Offline exceptions"><p className="muted">Sales rung up offline that the server could not bill. Handle each one with the customer, then record what was done.</p>
      <DataState s={exc}>{(r) => <Table head={['Sale id', 'Reason', 'When', '']} rows={r.map((x) => [x.clientSaleId, x.reason, when(x.createdAt), <button key="b" onClick={() => { const resolution = window.prompt('What was done about this sale?'); if (resolution && resolution.trim().length >= 3) void run(() => post(`/api/offline/exceptions/${x.id}/resolve`, { resolution: resolution.trim() }), exc.reload); }}>Resolve</button>])} empty="None open." />}</DataState></Card>}
    {can('comms.read') && <Card title="Messages (sandbox)"><DataState s={msgs}>{(r) => <Table head={['When', 'Channel', 'Purpose', 'To', 'Status', 'Provider']} rows={r.map((m) => [when(m.createdAt), m.channel, m.purpose, m.toAddress ?? '—', m.reason ? `${m.status}: ${m.reason}` : m.status, m.provider])} empty="No messages." />}</DataState></Card>}
    {can('export.accounting') && <Card title="Accounting exports"><p className="muted">Working data for your accountant. The GST sales register is not a GST return.</p>
      <div className="row"><button onClick={() => void download('/api/integrations/exports/journal.csv', 'journal.csv').catch((e) => setErr(errText(e)))}>Journal (CSV)</button>
        <button onClick={() => void download('/api/integrations/exports/gst-sales-register.csv', 'gst-sales-register.csv').catch((e) => setErr(errText(e)))}>GST sales register (CSV)</button></div>
      <p className="muted">Money in these files is {money(0)} formatted by your spreadsheet; amounts are exact decimals.</p></Card>}
  </>);
}
