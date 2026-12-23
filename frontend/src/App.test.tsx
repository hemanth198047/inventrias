import { render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import App from './App';
import { AuthProvider } from './auth';

function mockMe(status: number, body?: unknown) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(() => Promise.resolve(new Response(body ? JSON.stringify(body) : null, { status, headers: { 'Content-Type': 'application/json' } })));
}
const mount = () => render(<MemoryRouter><AuthProvider><App /></AuthProvider></MemoryRouter>);

describe('App gate', () => {
  afterEach(() => vi.restoreAllMocks());
  it('shows sign-in when there is no session', async () => {
    mockMe(401, { detail: 'no' }); mount();
    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeTruthy();
  });
  it('forces a password change before anything else', async () => {
    mockMe(200, { id: '1', username: 'owner', displayName: 'Owner', mustChangePassword: true, permissions: ['insights.owner'] }); mount();
    expect(await screen.findByRole('heading', { name: 'Choose a new password' })).toBeTruthy();
    expect(screen.queryByRole('navigation')).toBeNull();
  });
  it('shows only the menu items the user is allowed', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/auth/me')) return Promise.resolve(new Response(JSON.stringify({ id: '1', username: 'c', displayName: 'Cashier', mustChangePassword: false, permissions: ['sale.create', 'location.read'] }), { status: 200 }));
      return Promise.resolve(new Response('[]', { status: 200 }));
    });
    mount();
    await waitFor(() => expect(screen.getByRole('navigation')).toBeTruthy());
    expect(screen.getByRole('link', { name: 'Counter' })).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Purchasing' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Dashboard' })).toBeNull();
  });
});
