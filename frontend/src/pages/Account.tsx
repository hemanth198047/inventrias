import { useState } from 'react';
import { post } from '../api/client';
import { useAuth } from '../auth';
import { QrCode } from '../components/QrCode';
import { Card, Field, Notice, errText } from '../components/ui';

export default function AccountPage() {
  const { me, refresh } = useAuth();
  const [setup, setSetup] = useState<{ secret: string; otpauthUri: string } | null>(null);
  const [code, setCode] = useState(''); const [pw, setPw] = useState(''); const [codes, setCodes] = useState<string[] | null>(null);
  const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  async function run(fn: () => Promise<void>) { setErr(''); setOk(''); try { await fn(); } catch (e) { setErr(errText(e)); } }
  return (<>
    <h1>My account</h1>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <Card title="Two-step sign-in">
      {codes ? (<>
        <Notice kind="warn">Save these recovery codes somewhere safe, such as a password manager or a printed sheet. They are shown only now. Each works once if you lose your phone.</Notice>
        <pre className="receipt" aria-label="Recovery codes">{codes.join('\n')}</pre>
        <button className="primary" onClick={() => { setCodes(null); void refresh(); }}>I have saved them</button>
      </>) : me?.mfaEnabled ? (<>
        <p>Two-step sign-in is <b>on</b>. Signing in needs your password and a code from your authenticator app.</p>
        <div className="row"><Field label="Your password"><input type="password" value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="current-password" /></Field>
          <Field label="Current code or a recovery code"><input value={code} onChange={(e) => setCode(e.target.value)} autoComplete="one-time-code" /></Field>
          <button className="danger" disabled={!pw || !code} onClick={() => void run(async () => { await post('/api/auth/mfa/disable', { password: pw, code: code.trim() }); setPw(''); setCode(''); setOk('Two-step sign-in is off.'); await refresh(); })}>Turn off</button></div>
      </>) : setup ? (<>
        <p>1. In an authenticator app (Google Authenticator, Microsoft Authenticator, Aegis, 1Password…) scan this code, or choose <i>Enter a setup key</i> and type the key below it. Use <i>Time based</i>.</p>
        <QrCode text={setup.otpauthUri} label="Two-step sign-in setup code" size={180} />
        <pre className="receipt" aria-label="Setup key">{setup.secret.replace(/(.{4})/g, '$1 ').trim()}</pre>
        
        <p>2. Type the 6-digit code the app shows now.</p>
        <div className="row"><Field label="Code"><input value={code} onChange={(e) => setCode(e.target.value)} inputMode="numeric" autoComplete="one-time-code" /></Field>
          <button className="primary" disabled={code.trim().length < 6} onClick={() => void run(async () => { const r = await post<{ codes: string[] }>('/api/auth/mfa/enable', { code: code.trim() }); setCodes(r.codes); setSetup(null); setCode(''); })}>Turn on</button>
          <button onClick={() => { setSetup(null); setCode(''); }}>Cancel</button></div>
      </>) : (<>
        <p>Add a second step so a stolen password is not enough to get into the shop's books and stock.</p>
        <button className="primary" onClick={() => void run(async () => setSetup(await post('/api/auth/mfa/setup')))}>Set up</button>
      </>)}
    </Card>
  </>);
}
