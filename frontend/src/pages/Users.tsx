import { useState } from 'react';
import { del, get, post } from '../api/client';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, useAsync, when } from '../components/ui';

interface Role { code: string; name: string; description: string; }
interface Loc { id: string; code: string; name: string; }
interface Assignment { id: string; roleCode: string; roleName: string; locationId?: string; locationCode?: string; }
interface User { id: string; username: string; displayName: string; status: string; mustChangePassword: boolean; locked: boolean; mfaEnabled: boolean; lastLoginAt?: string; assignments: Assignment[]; }

export default function UsersPage() {
  const { me, can } = useAuth();
  const users = useAsync(() => get<User[]>('/api/users'), []);
  const roles = useAsync(() => get<Role[]>('/api/users/roles'), []);
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const manage = can('user.manage');
  const [nu, setNu] = useState({ username: '', displayName: '', password: '', role: 'CASHIER', location: '' });
  const [add, setAdd] = useState<Record<string, { role: string; location: string }>>({});
  async function run(fn: () => Promise<unknown>, done: string) { setErr(''); setOk(''); try { await fn(); setOk(done); users.reload(); } catch (e) { setErr(errText(e)); } }
  const roleHint = roles.data?.find((r) => r.code === nu.role)?.description;
  return (<>
    <h1>Users</h1>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    {manage && <Card title="Add a user">
      <form onSubmit={(e) => { e.preventDefault(); void run(async () => { await post('/api/users', { username: nu.username.trim(), displayName: nu.displayName.trim(), temporaryPassword: nu.password, roles: [{ roleCode: nu.role, locationId: nu.location || undefined }] }); setNu({ ...nu, username: '', displayName: '', password: '' }); }, 'User created. Give them the temporary password; they must change it at first sign-in.'); }}>
        <div className="row">
          <Field label="Username"><input value={nu.username} onChange={(e) => setNu({ ...nu, username: e.target.value })} autoComplete="off" required /></Field>
          <Field label="Name"><input value={nu.displayName} onChange={(e) => setNu({ ...nu, displayName: e.target.value })} required /></Field>
          <Field label="Temporary password" hint="At least 10 characters"><input value={nu.password} onChange={(e) => setNu({ ...nu, password: e.target.value })} autoComplete="off" required /></Field>
        </div>
        <div className="row">
          <Field label="Role" hint={roleHint}><select value={nu.role} onChange={(e) => setNu({ ...nu, role: e.target.value })}>{roles.data?.map((r) => <option key={r.code} value={r.code}>{r.name}</option>)}</select></Field>
          <Field label="Where"><select value={nu.location} onChange={(e) => setNu({ ...nu, location: e.target.value })}><option value="">Every location</option>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code} only</option>)}</select></Field>
          <button className="primary">Create user</button>
        </div>
      </form>
    </Card>}
    <Card title="People"><DataState s={users}>{(list) => <Table head={['User', 'Access', 'Status', 'Last sign-in', '']} rows={list.map((u) => [
      <><b>{u.displayName}</b><br /><small className="muted">{u.username}</small></>,
      <div key="a">{u.assignments.length === 0 && <span className="muted">No access</span>}{u.assignments.map((a) => <div key={a.id}>{a.roleName} · {a.locationCode ?? 'all locations'} {manage && <button aria-label={`Remove ${a.roleName} from ${u.username}`} onClick={() => void run(() => del(`/api/users/${u.id}/roles/${a.id}`), 'Access removed.')}>✕</button>}</div>)}
        {manage && <form className="row" onSubmit={(e) => { e.preventDefault(); const v = add[u.id]; if (v?.role) void run(() => post(`/api/users/${u.id}/roles`, { roleCode: v.role, locationId: v.location || undefined }), 'Access added.'); }}>
          <select aria-label={`Role to add for ${u.username}`} value={add[u.id]?.role ?? ''} onChange={(e) => setAdd({ ...add, [u.id]: { location: add[u.id]?.location ?? '', role: e.target.value } })}><option value="">Add role…</option>{roles.data?.map((r) => <option key={r.code} value={r.code}>{r.name}</option>)}</select>
          <select aria-label={`Location for ${u.username}`} value={add[u.id]?.location ?? ''} onChange={(e) => setAdd({ ...add, [u.id]: { role: add[u.id]?.role ?? '', location: e.target.value } })}><option value="">All</option>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select><button disabled={!add[u.id]?.role}>Add</button></form>}</div>,
      <span key="s">{u.status === 'ACTIVE' ? <span className="tag">active</span> : <span className="tag">disabled</span>}{u.locked && <span className="tag">locked</span>}{u.mustChangePassword && <span className="tag">must change password</span>}{u.mfaEnabled && <span className="tag">2-step</span>}</span>,
      when(u.lastLoginAt),
      manage && u.id !== me?.id ? <div key="m">
        {u.status === 'ACTIVE' ? <button onClick={() => { if (window.confirm(`Disable ${u.displayName}? They are signed out at once.`)) void run(() => post(`/api/users/${u.id}/status`, { status: 'DISABLED' }), 'User disabled.'); }}>Disable</button> : <button onClick={() => void run(() => post(`/api/users/${u.id}/status`, { status: 'ACTIVE' }), 'User enabled.')}>Enable</button>}{' '}
        <button onClick={() => { const pw = window.prompt(`New temporary password for ${u.displayName} (12+ characters). They must change it at next sign-in and are signed out everywhere.`); if (pw) void run(() => post(`/api/users/${u.id}/reset-password`, { temporaryPassword: pw }), 'Password reset.'); }}>Reset password</button>{' '}
        {u.locked && <button onClick={() => void run(() => post(`/api/users/${u.id}/unlock`), 'Unlocked.')}>Unlock</button>}{' '}
        {u.mfaEnabled && <button onClick={() => { if (window.confirm(`Remove two-step sign-in for ${u.displayName}? Only do this after checking it is really them.`)) void run(() => post(`/api/users/${u.id}/reset-mfa`), 'Two-step sign-in removed.'); }}>Reset 2-step</button>}
      </div> : ''])} />}</DataState></Card>
  </>);
}
