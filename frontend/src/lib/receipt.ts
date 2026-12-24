export interface ReceiptSale {
  invoiceNo: string; soldAt: string; total: number; taxable: number; cgst: number; sgst: number; igst: number; cess?: number; roundOff: number; changeGiven: number;
  cashier: string; customerName?: string; customerGstin?: string;
  seller?: { legalName?: string; gstin?: string; address?: string; stateCode?: string; locationName?: string };
  lines: { name: string; sku: string; hsnSac?: string; gstRatePct?: number; quantity: number; unitPrice: number; lineTotal: number; taxable?: number }[];
  payments: { method: string; amount: number; reference?: string; verification?: string }[];
}
export interface Formatters { money: (v: number) => string; qty: (v: number) => string; when: (iso: string) => string; }

const ONES = ['', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine', 'ten', 'eleven', 'twelve', 'thirteen', 'fourteen', 'fifteen', 'sixteen', 'seventeen', 'eighteen', 'nineteen'];
const TENS = ['', '', 'twenty', 'thirty', 'forty', 'fifty', 'sixty', 'seventy', 'eighty', 'ninety'];
function below100(n: number): string { return n < 20 ? ONES[n] : TENS[Math.floor(n / 10)] + (n % 10 ? ' ' + ONES[n % 10] : ''); }
function below1000(n: number): string { const h = Math.floor(n / 100), r = n % 100; return [h ? ONES[h] + ' hundred' : '', r ? below100(r) : ''].filter(Boolean).join(' '); }
/** Rupees in words, Indian grouping (thousand, lakh, crore), e.g. 1234.5 -> "One thousand two hundred thirty four rupees and fifty paise only". */
export function amountInWords(amount: number): string {
  const paiseTotal = Math.round(Math.abs(amount) * 100); let rupees = Math.floor(paiseTotal / 100); const paise = paiseTotal % 100;
  const parts: string[] = [];
  const crore = Math.floor(rupees / 10000000); rupees %= 10000000;
  const lakh = Math.floor(rupees / 100000); rupees %= 100000;
  const thousand = Math.floor(rupees / 1000); rupees %= 1000;
  if (crore) parts.push(below1000(crore) + ' crore');
  if (lakh) parts.push(below100(lakh) + ' lakh');
  if (thousand) parts.push(below100(thousand) + ' thousand');
  if (rupees) parts.push(below1000(rupees));
  const r = parts.join(' ') || 'zero';
  const text = `${r} rupees` + (paise ? ` and ${below100(paise)} paise` : '') + ' only';
  return (amount < 0 ? 'minus ' : '') + text.charAt(0).toUpperCase() + text.slice(1);
}
/** Tax per HSN/SAC and rate, only when every line has an HSN and a taxable value (otherwise the summary would be a guess). */
export function hsnSummary(lines: ReceiptSale['lines']): { hsn: string; rate: number; taxable: number; tax: number }[] | null {
  if (!lines.length || lines.some((l) => !l.hsnSac || l.taxable === undefined || l.taxable === null || l.gstRatePct === undefined || l.gstRatePct === null)) return null;
  const m = new Map<string, { hsn: string; rate: number; taxable: number; tax: number }>();
  for (const l of lines) {
    const k = `${l.hsnSac}|${Number(l.gstRatePct)}`; const g = m.get(k) ?? { hsn: l.hsnSac!, rate: Number(l.gstRatePct), taxable: 0, tax: 0 };
    g.taxable = Math.round((g.taxable + l.taxable!) * 100) / 100; g.tax = Math.round((g.tax + (l.lineTotal - l.taxable!)) * 100) / 100; m.set(k, g);
  }
  return [...m.values()];
}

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
  const pos = sale.customerGstin?.slice(0, 2);
  if (pos && /^\d{2}$/.test(pos)) L.push(`Place of supply: state code ${pos}`);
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
  L.push(pad('TOTAL', f.money(sale.total), width));
  L.push(...wrap(amountInWords(sale.total), width), rule);
  const hs = hsnSummary(sale.lines);
  if (hs) {
    L.push('HSN/SAC summary');
    for (const g of hs) L.push(pad(`  ${g.hsn} @${g.rate}%`, `${f.money(g.taxable)} + tax ${f.money(g.tax)}`, width));
    L.push(rule);
  }
  for (const p of sale.payments) {
    L.push(pad(p.method, f.money(p.amount), width));
    if (p.reference) L.push(`  ref ${p.reference}${p.verification === 'MANUAL_CONFIRMED_BY_CASHIER' ? ' (confirmed by cashier)' : ''}`);
  }
  if (sale.changeGiven > 0) L.push(pad('Change', f.money(sale.changeGiven), width));
  return L.join('\n');
}
