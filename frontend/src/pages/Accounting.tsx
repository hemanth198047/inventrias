import { useState } from 'react';
import { get, post, qs } from '../api/client';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, money, useAsync } from '../components/ui';

interface Row { code: string; name: string; type: string; debit: number; credit: number; balance: number; }
interface Pnl { totalIncome: number; totalExpenses: number; netProfit: number; income: Row[]; expenses: Row[]; }
interface Ledger { entryNo: string; date: string; memo: string; sourceType: string; debit: number; credit: number; }
interface Party { partyId: string; name: string; balance: number; }
interface Loc { id: string; code: string; }
const iso = (d: Date) => d.toISOString().slice(0, 10);

export default function AccountingPage() {
  const { can } = useAuth();
  const today = new Date(); const [from, setFrom] = useState(iso(new Date(today.getFullYear(), today.getMonth(), 1))); const [to, setTo] = useState(iso(today));
  const tb = useAsync(() => get<Row[]>('/api/accounting/trial-balance' + qs({ asOf: to })), [to]);
  const pnl = useAsync(() => get<Pnl>('/api/accounting/profit-loss' + qs({ from, to })), [from, to]);
  const rec = useAsync(() => get<Party[]>('/api/accounting/receivables'), []);
  const pay = useAsync(() => get<Party[]>('/api/accounting/payables-ledger'), []);
  const [acct, setAcct] = useState('1000'); const ledger = useAsync(() => get<Ledger[]>(`/api/accounting/ledger/${acct}` + qs({ from, to })), [acct, from, to]);
  return (<>
    <h1>Books</h1>
    <Notice kind="info">Operational books for running the shop. They are not audited statements and not a GST return; your accountant should review them.</Notice>
    <div className="row"><Field label="From"><input type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} /></Field><Field label="To"><input type="date" value={to} min={from} onChange={(e) => setTo(e.target.value)} /></Field></div>
    <Card title="Profit and loss"><DataState s={pnl}>{(p) => (<>
      <div className="grid"><div className="stat"><b>{money(p.totalIncome)}</b><span>Income</span></div><div className="stat"><b>{money(p.totalExpenses)}</b><span>Expenses (incl. cost of goods)</span></div><div className="stat"><b>{money(p.netProfit)}</b><span>Net profit</span></div></div>
      <Table head={['Account', 'Amount']} rows={[...p.income, ...p.expenses].map((r) => [`${r.code} ${r.name}`, money(r.balance)])} empty="No postings in this period." /></>)}</DataState></Card>
    <Card title={`Trial balance as of ${to}`}><DataState s={tb}>{(r) => <Table head={['Account', 'Type', 'Debit', 'Credit']} rows={[...r.map((x) => [`${x.code} ${x.name}`, x.type, money(x.debit), money(x.credit)]), ['Total', '', money(r.reduce((s, x) => s + x.debit, 0)), money(r.reduce((s, x) => s + x.credit, 0))]]} />}</DataState></Card>
    <Card title="Account history">
      <div className="row"><Field label="Account"><select value={acct} onChange={(e) => setAcct(e.target.value)}>{tb.data?.map((r) => <option key={r.code} value={r.code}>{r.code} {r.name}</option>)}</select></Field></div>
      <DataState s={ledger}>{(r) => <Table head={['Date', 'Entry', 'Source', 'Memo', 'Debit', 'Credit']} rows={r.map((x) => [x.date, x.entryNo, x.sourceType, x.memo, x.debit ? money(x.debit) : '', x.credit ? money(x.credit) : ''])} empty="Nothing posted to this account in the period." />}</DataState></Card>
    <Card title="Customers owe you"><DataState s={rec}>{(r) => <Table head={['Customer', 'Owes']} rows={r.map((x) => [x.name, money(x.balance)])} empty="Nobody owes you anything." />}</DataState></Card>
    <Card title="You owe suppliers"><DataState s={pay}>{(r) => <Table head={['Supplier', 'You owe']} rows={r.map((x) => [x.name, money(x.balance)])} empty="You owe no supplier." />}</DataState></Card>
    {can('accounting.post') && <Expense />}
  </>);
}

function Expense() {
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [v, setV] = useState({ loc: '', date: iso(new Date()), code: '5400', amount: '', from: 'CASH', payee: '', desc: '' }); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const set = (k: keyof typeof v) => (e: React.ChangeEvent<HTMLInputElement | HTMLSelectElement>) => setV({ ...v, [k]: e.target.value });
  async function submit(e: React.FormEvent) { e.preventDefault(); setErr(''); setOk(''); try { await post('/api/accounting/expenses', { locationId: v.loc || locs.data?.[0]?.id, date: v.date, accountCode: v.code, amount: v.amount, paidFrom: v.from, payee: v.payee || undefined, description: v.desc }); setOk('Expense recorded.'); setV({ ...v, amount: '', payee: '', desc: '' }); } catch (x) { setErr(errText(x)); } }
  return (<Card title="Record an expense">
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <form onSubmit={submit}><div className="row">
      <Field label="Location"><select value={v.loc} onChange={set('loc')}>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select></Field>
      <Field label="Date"><input type="date" value={v.date} onChange={set('date')} /></Field>
      <Field label="Account code" hint="5400–5430, 5900 other"><input size={5} value={v.code} onChange={set('code')} /></Field>
      <Field label="Amount (₹)"><input size={8} inputMode="decimal" value={v.amount} onChange={set('amount')} required /></Field>
      <Field label="Paid from"><select value={v.from} onChange={set('from')}><option value="CASH">Cash</option><option value="BANK">Bank</option><option value="UPI">UPI</option></select></Field>
      <Field label="Paid to"><input value={v.payee} onChange={set('payee')} /></Field>
      <Field label="What for"><input value={v.desc} onChange={set('desc')} required minLength={3} /></Field>
      <button className="primary">Record</button></div></form>
  </Card>);
}
