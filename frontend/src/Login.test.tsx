import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider, LoginPage } from './auth';

describe('two-step login', () => {
  afterEach(() => vi.restoreAllMocks());
  it('asks for the code after the password, then sends it with the same credentials', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation((input, init) => {
      const url = String(input);
      if (url.includes('/api/auth/me')) return Promise.resolve(new Response(JSON.stringify({ detail: 'x' }), { status: 401 }));
      if (url.includes('/api/auth/login')) {
        const b = JSON.parse(String(init?.body)); bodies.push(b);
        return Promise.resolve(b.otp
          ? new Response(JSON.stringify({ id: '1', username: 'u', displayName: 'U', mustChangePassword: false, permissions: [] }), { status: 200 })
          : new Response(JSON.stringify({ detail: 'Enter the 6-digit code.', code: 'MFA_REQUIRED' }), { status: 401 }));
      }
      return Promise.resolve(new Response(null, { status: 204 }));
    });
    render(<AuthProvider><LoginPage /></AuthProvider>);
    fireEvent.change(await screen.findByLabelText('Username'), { target: { value: 'u' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'a-long-password' } });
    expect(screen.queryByLabelText(/Verification code/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    const otp = await screen.findByLabelText(/Verification code/);
    fireEvent.change(otp, { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[0]).toEqual({ username: 'u', password: 'a-long-password' });
    expect(bodies[1]).toEqual({ username: 'u', password: 'a-long-password', otp: '123456' });
  });
});
