import { describe, expect, it } from 'vitest';
import { barcodeFor, gtinValid } from './barcode';

describe('barcodes', () => {
  it('validates check digits', () => {
    expect(gtinValid('8901234567890')).toBe(true);
    expect(gtinValid('8901234567891')).toBe(false);
    expect(gtinValid('4006381333931')).toBe(true);
    expect(gtinValid('12345670')).toBe(true);       // EAN-8
    expect(gtinValid('036000291452')).toBe(true);   // UPC-A
  });
  it('picks the origin and symbology the server expects', () => {
    expect(barcodeFor('')).toEqual({ origin: 'INTERNAL_GENERATED', symbology: 'EAN13', primary: true });
    expect(barcodeFor(' 8901234567890 ')).toMatchObject({ code: '8901234567890', origin: 'EXTERNAL_MANUFACTURER', symbology: 'EAN13' });
    expect(barcodeFor('036000291452').symbology).toBe('UPCA');
    expect(barcodeFor('OLD-SHOP-77')).toMatchObject({ origin: 'SUPPLIER_ASSIGNED', symbology: 'CODE128' });
  });
  it('refuses a standard-looking number with a wrong check digit', () => {
    expect(() => barcodeFor('8901234567891')).toThrow('check');
  });
});
