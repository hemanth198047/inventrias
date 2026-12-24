import { describe, expect, it } from 'vitest';
import { receiptText, wrap, type ReceiptSale } from './receipt';

const f = { money: (v: number) => `Rs ${v.toFixed(2)}`, qty: (v: number) => String(v), when: () => '23 Dec 2026, 11:15 pm' };
const sale: ReceiptSale = {
  invoiceNo: 'INV/2026-27/000007', soldAt: '2026-12-23T17:45:00Z', total: 210, taxable: 200, cgst: 5, sgst: 5, igst: 0, roundOff: 0, changeGiven: 90, cashier: 'ravi', customerName: 'B2B Buyer', customerGstin: '29AAAAA0000A1Z5',
  seller: { legalName: 'Abhis Corner Pvt Ltd', gstin: '29ABCDE1234F1Z5', address: '12 MG Road, Bengaluru, 560001', locationName: 'Main Store' },
  lines: [{ name: 'Basmati rice premium aged long grain 5kg bag', sku: 'RICE-5', hsnSac: '1006', gstRatePct: 5, quantity: 2, unitPrice: 105, lineTotal: 210 }],
  payments: [{ method: 'CASH', amount: 300 }],
};

describe('receiptText', () => {
  const lines = receiptText(sale, f).split('\n');
  it('prints seller, customer GSTIN, HSN and rate', () => {
    const t = lines.join('\n');
    for (const needle of ['Abhis Corner Pvt Ltd', 'GSTIN 29ABCDE1234F1Z5', '12 MG Road, Bengaluru, 560001', 'Customer GSTIN 29AAAAA0000A1Z5', 'HSN 1006', 'GST 5%', 'Invoice INV/2026-27/000007']) expect(t).toContain(needle);
  });
  it('never exceeds 42 characters per line, so it fits 80 mm paper', () => { for (const l of lines) expect(l.length).toBeLessThanOrEqual(42); });
  it('right-aligns amounts and shows totals, payment and change', () => {
    const total = lines.find((l) => l.startsWith('TOTAL'))!; expect(total.endsWith('Rs 210.00')).toBe(true); expect(total.length).toBe(42);
    expect(lines.some((l) => l.startsWith('CASH') && l.endsWith('Rs 300.00'))).toBe(true);
    expect(lines.some((l) => l.startsWith('Change') && l.endsWith('Rs 90.00'))).toBe(true);
  });
  it('leaves out what was never entered instead of inventing it', () => {
    const bare = receiptText({ ...sale, seller: undefined, customerGstin: undefined, customerName: undefined, lines: [{ ...sale.lines[0], hsnSac: undefined, gstRatePct: undefined }] }, f);
    expect(bare).not.toContain('GSTIN'); expect(bare).not.toContain('HSN'); expect(bare).not.toContain('Customer');
    expect(bare.startsWith('Invoice INV/')).toBe(true);
  });
  it('shows IGST only when charged and marks cashier-confirmed UPI', () => {
    const t = receiptText({ ...sale, cgst: 0, sgst: 0, igst: 10, payments: [{ method: 'UPI', amount: 210, reference: 'UTR1', verification: 'MANUAL_CONFIRMED_BY_CASHIER' }] }, f);
    expect(t).toContain('IGST'); expect(t).not.toContain('CGST'); expect(t).toContain('ref UTR1 (confirmed by cashier)');
  });
  it('does not call itself a tax invoice', () => { expect(lines.join('\n').toLowerCase()).not.toContain('tax invoice'); });
});

describe('wrap', () => {
  it('breaks on spaces and cuts words longer than the width', () => {
    expect(wrap('aaa bbb ccc', 7)).toEqual(['aaa bbb', 'ccc']);
    expect(wrap('abcdefghij', 4)).toEqual(['abcd', 'efgh', 'ij']);
  });
});
