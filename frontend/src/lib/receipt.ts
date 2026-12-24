export interface ReceiptSale {
  invoiceNo: string; soldAt: string; total: number; taxable: number; cgst: number; sgst: number; igst: number; cess?: number; roundOff: number; changeGiven: number;
  cashier: string; customerName?: string; customerGstin?: string;
  seller?: { legalName?: string; gstin?: string; address?: string; stateCode?: string; locationName?: string };
  lines: { name: string; sku: string; hsnSac?: string; gstRatePct?: number; quantity: number; unitPrice: number; lineTotal: number }[];
  payments: { method: string; amount: number; reference?: string; verification?: string }[];
}
export interface Formatters { money: (v: number) => string; qty: (v: number) => string; when: (iso: string) => string; }

/** Wraps on spaces so no line is longer than width (a word longer than width is cut). */
export function wrap(text: string, width: number): string[] {
  const out: string[] = []; let line = '';
  for (const word of text.split(/\s+/).filter(Boolean)) {
    let w = word;
    while (w.length > width) { if (line) { out.push(line); line = ''; } out.push(w.slice(0, width)); w = w.slice(width); }
    if (!line) line = w; else if ((line + ' ' + w).length <= width) line += ' ' + w; else { out.push(line); line = w; }
  }
  if (line) out.push(line);
  return out;
}
const pad = (left: string, right: string, width: number) => left + ' '.repeat(Math.max(1, width - left.length - right.length)) + right;

/**
 * Plain-text invoice for screen, A4 or an 80 mm thermal printer (42 characters wide).
 * It prints only what the system holds: a seller GSTIN, address or HSN that was never entered is left out, not invented.
 * The heading says "Invoice" and does not claim to be a statutory tax invoice; the owner confirms the format suits their filings.
 */
export function receiptText(sale: ReceiptSale, f: Formatters, width = 42): string {
  const L: string[] = []; const rule = '-'.repeat(width);
  const s = sale.seller;
  if (s?.legalName) L.push(...wrap(s.legalName, width));
  if (s?.locationName && s.locationName !== s.legalName) L.push(...wrap(s.locationName, width));
  if (s?.address) L.push(...wrap(s.address, width));
  if (s?.gstin) L.push(`GSTIN ${s.gstin}`);
  if (L.length) L.push(rule);
  L.push(`Invoice ${sale.invoiceNo}`, f.when(sale.soldAt), `Cashier ${sale.cashier}`);
  if (sale.customerName) L.push(...wrap(`Customer ${sale.customerName}`, width));
  if (sale.customerGstin) L.push(`Customer GSTIN ${sale.customerGstin}`);
  L.push(rule);
  for (const l of sale.lines) {
    L.push(...wrap(l.name, width));
    const meta = [l.sku, l.hsnSac ? `HSN ${l.hsnSac}` : '', l.gstRatePct !== undefined && l.gstRatePct !== null ? `GST ${Number(l.gstRatePct)}%` : ''].filter(Boolean).join('  ');
    L.push(...wrap(meta, width).map((x) => `  ${x}`));
    L.push(pad(`  ${f.qty(l.quantity)} x ${f.money(l.unitPrice)}`, f.money(l.lineTotal), width));
  }
  L.push(rule, pad('Taxable value', f.money(sale.taxable), width));
  if (sale.cgst || sale.sgst) { L.push(pad('CGST', f.money(sale.cgst), width), pad('SGST', f.money(sale.sgst), width)); }
  if (sale.igst) L.push(pad('IGST', f.money(sale.igst), width));
  if (sale.cess) L.push(pad('Cess', f.money(sale.cess), width));
  if (sale.roundOff) L.push(pad('Round-off', f.money(sale.roundOff), width));
  L.push(pad('TOTAL', f.money(sale.total), width), rule);
  for (const p of sale.payments) {
    L.push(pad(p.method, f.money(p.amount), width));
    if (p.reference) L.push(`  ref ${p.reference}${p.verification === 'MANUAL_CONFIRMED_BY_CASHIER' ? ' (confirmed by cashier)' : ''}`);
  }
  if (sale.changeGiven > 0) L.push(pad('Change', f.money(sale.changeGiven), width));
  return L.join('\n');
}
