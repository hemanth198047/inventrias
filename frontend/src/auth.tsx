import { createContext, useCallback, useContext, useEffect, useMemo, useState, type FormEvent, type ReactNode } from 'react';
import { ApiError, get, post, setUnauthorizedHandler } from './api/client';
import { Field, Notice, errText } from './components/ui';

export interface Me { id: string; username: string; displayName: string; mustChangePassword: boolean; permissions: string[]; mfaEnabled?: boolean; restaurantEnabled?: boolean; }
interface AuthState { me: Me | null; ready: boolean; can: (perm: string) => boolean; signIn: (u: string, p: string, otp?: string) => Promise<void>; signOut: () => Promise<void>; refresh: () => Promise<void>; }
const ME_KEY = 'retail.me';
const Ctx = createContext<AuthState | null>(null);
export const useAuth = () => { const c = useContext(Ctx); if (!c) throw new Error('AuthProvider missing'); return c; };

export function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null);
  const [ready, setReady] = useState(false);
  const refresh = useCallback(async () => {
    try { const m = await get<Me>('/api/auth/me'); setMe(m); try { localStorage.setItem(ME_KEY, JSON.stringify(m)); } catch { /* storage may be unavailable */ } }
    catch (e) {
      if (e instanceof ApiError && e.status === 0) {
        // No connection while reloading: reopen the last signed-in screen so a queued sale can still be seen and sent later. This is only the menu;
        // every server call is still checked against the real session, so nothing can be read or changed from the cached copy.
        let cached: Me | null = null; try { cached = JSON.parse(localStorage.getItem(ME_KEY) ?? 'null') as Me | null; } catch { cached = null; }
        setMe(cached);
      } else {
        if (!(e instanceof ApiError) || e.status !== 401) console.warn(e);
        try { localStorage.removeItem(ME_KEY); } catch { /* ignore */ }
        setMe(null);
      }
    }
    setReady(true);
  }, []);
  useEffect(() => { setUnauthorizedHandler(() => { try { localStorage.removeItem(ME_KEY); } catch { /* ignore */ } setMe(null); }); refresh(); return () => setUnauthorizedHandler(null); }, [refresh]);
  const value = useMemo<AuthState>(() => ({
    me, ready, refresh,
    can: (p) => !!me && me.permissions.includes(p),
    signIn: async (username, password, otp) => { await get('/api/auth/csrf'); { const m = await post<Me>('/api/auth/login', { username, password, ...(otp ? { otp } : {}) }); setMe(m); try { localStorage.setItem(ME_KEY, JSON.stringify(m)); } catch { /* ignore */ } } },
    signOut: async () => { try { await post('/api/auth/logout'); } catch { /* the session may already be gone */ } try { localStorage.removeItem(ME_KEY); } catch { /* ignore */ } setMe(null); },
  }), [me, ready, refresh]);
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function LoginPage() {
  const { signIn } = useAuth();
  const resetToken = window.location.pathname === '/reset-password' ? new URLSearchParams(window.location.search).get('token') : null;
  const [mode, setMode] = useState<'login' | 'forgot' | 'reset'>(resetToken ? 'reset' : 'login');
  const [emailReset, setEmailReset] = useState(false);
  const [notice, setNotice] = useState('');
  useEffect(() => { get<{ passwordResetByEmail: boolean }>('/api/auth/options').then((o) => setEmailReset(o.passwordResetByEmail)).catch(() => setEmailReset(false)); }, []);
  const [u, setU] = useState(''); const [p, setP] = useState(''); const [otp, setOtp] = useState(''); const [needOtp, setNeedOtp] = useState(false); const [err, setErr] = useState(''); const [busy, setBusy] = useState(false);
  const [pw2, setPw2] = useState('');
  async function submit(e: FormEvent) { e.preventDefault(); setBusy(true); setErr(''); try { await signIn(u.trim(), p, otp.trim()); } catch (x) { if (x instanceof ApiError && (x.code === 'MFA_REQUIRED' || x.code === 'MFA_INVALID')) setNeedOtp(true); setErr(errText(x)); } setBusy(false); }
  async function forgot(e: FormEvent) {
    e.preventDefault(); setBusy(true); setErr('');
    try { await get('/api/auth/csrf'); const r = await post<{ message: string }>('/api/auth/forgot-password', { identifier: u.trim() }); setNotice(r.message); setMode('login'); } catch (x) { setErr(errText(x)); }
    setBusy(false);
  }
  async function redeem(e: FormEvent) {
    e.preventDefault(); setErr('');
    if (p !== pw2) { setErr('The two passwords are different.'); return; }
    setBusy(true);
    try { await get('/api/auth/csrf'); await post('/api/auth/reset-password', { token: resetToken, newPassword: p }); window.history.replaceState(null, '', '/'); setP(''); setPw2(''); setNotice('Your password was changed. Sign in with the new password.'); setMode('login'); } catch (x) { setErr(errText(x)); }
    setBusy(false);
  }
  if (mode === 'forgot') return (
    <main className="center"><form className="card narrow" onSubmit={forgot}>
      <h1>Forgot password</h1>
      {err && <Notice kind="error">{err}</Notice>}
      <Field label="Username or email" hint="If the account has an email address, we send a link that works once."><input value={u} onChange={(e) => setU(e.target.value)} autoFocus required /></Field>
      <button className="primary" disabled={busy || !u.trim()}>{busy ? 'Sending…' : 'Send reset link'}</button>
      <button type="button" onClick={() => { setMode('login'); setErr(''); }}>Back to sign in</button>
    </form></main>);
  if (mode === 'reset') return (
    <main className="center"><form className="card narrow" onSubmit={redeem}>
      <h1>Choose a new password</h1>
      {err && <Notice kind="error">{err}</Notice>}
      <Field label="New password" hint="At least 10 characters; avoid your name or common words."><input type="password" value={p} onChange={(e) => setP(e.target.value)} autoComplete="new-password" autoFocus required /></Field>
      <Field label="New password again"><input type="password" value={pw2} onChange={(e) => setPw2(e.target.value)} autoComplete="new-password" required /></Field>
      <button className="primary" disabled={busy || !p || !pw2}>Set password</button>
      <button type="button" onClick={() => { window.history.replaceState(null, '', '/'); setMode('login'); setErr(''); }}>Back to sign in</button>
    </form></main>);
  return (
    <main className="center">
      <form className="card narrow" onSubmit={submit}>
        <h1>Sign in</h1>
        {notice && <Notice kind="ok">{notice}</Notice>}
        {err && <Notice kind="error">{err}</Notice>}
        <Field label="Username"><input value={u} onChange={(e) => setU(e.target.value)} autoComplete="username" autoFocus required /></Field>
        <Field label="Password"><input type="password" value={p} onChange={(e) => setP(e.target.value)} autoComplete="current-password" required /></Field>
        {needOtp && <Field label="Verification code" hint="From your authenticator app, or one of your recovery codes."><input value={otp} onChange={(e) => setOtp(e.target.value)} autoComplete="one-time-code" inputMode="text" autoFocus required /></Field>}
        <button className="primary" disabled={busy || !u || !p || (needOtp && !otp)}>{busy ? 'Signing in…' : 'Sign in'}</button>
        {emailReset ? <button type="button" onClick={() => { setMode('forgot'); setErr(''); setNotice(''); }}>Forgot password?</button>
          : <p className="muted">Forgot your password? Ask the owner to reset it from Users.</p>}
      </form>
    </main>
  );
}

export function ChangePasswordPage() {
  const { me, signOut } = useAuth();
  const [cur, setCur] = useState(''); const [next, setNext] = useState(''); const [again, setAgain] = useState('');
  const [err, setErr] = useState(''); const [done, setDone] = useState(false);
  async function submit(e: FormEvent) {
    e.preventDefault(); setErr('');
    if (next !== again) { setErr('The two new passwords are different.'); return; }
    try { await post('/api/auth/change-password', { currentPassword: cur, newPassword: next }); setDone(true); } catch (x) { setErr(errText(x)); }
  }
  if (done) return <main className="center"><div className="card narrow"><Notice kind="ok">Password changed. Please sign in again with the new password.</Notice><button className="primary" onClick={() => void signOut()}>Go to sign in</button></div></main>;
  return (
    <main className="center">
      <form className="card narrow" onSubmit={submit}>
        <h1>Choose a new password</h1>
        {me?.mustChangePassword && <Notice kind="warn">You must change the starting password before you can continue.</Notice>}
        {err && <Notice kind="error">{err}</Notice>}
        <Field label="Current password"><input type="password" value={cur} onChange={(e) => setCur(e.target.value)} autoComplete="current-password" required /></Field>
        <Field label="New password" hint="At least 10 characters; avoid your name or common words."><input type="password" value={next} onChange={(e) => setNext(e.target.value)} autoComplete="new-password" required /></Field>
        <Field label="New password again"><input type="password" value={again} onChange={(e) => setAgain(e.target.value)} autoComplete="new-password" required /></Field>
        <button className="primary">Change password</button>
      </form>
    </main>
  );
}
