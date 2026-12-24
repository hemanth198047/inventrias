import { render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

vi.mock('qrcode', () => ({ default: { toDataURL: vi.fn(async (t: string) => { if (t.length > 50) throw new Error('too long'); return `data:image/png;base64,${btoa(t)}`; }) } }));
import { QrCode } from './QrCode';

describe('QrCode', () => {
  it('shows an image labelled for screen readers', async () => {
    render(<QrCode text="upi://pay?pa=a@b" label="UPI payment QR" />);
    const img = await screen.findByAltText('UPI payment QR');
    expect(img.getAttribute('src')).toContain('data:image/png');
  });
  it('falls back to a plain message when the text cannot fit', async () => {
    render(<QrCode text={'x'.repeat(100)} label="big" />);
    await waitFor(() => expect(screen.getByText(/too long to show as a QR code/)).toBeTruthy());
  });
});
