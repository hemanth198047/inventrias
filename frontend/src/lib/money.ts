/** Money is handled as integer paise so sums never drift. The server is the authority on totals and tax; this is for display and the cart preview only. */
export type Paise = bigint;

export function parsePaise(input: string | number): Paise {
  const s = typeof input === 'number' ? input.toFixed(2) : input.trim();
  const m = /^(-?)(\d+)(?:\.(\d{1,2}))?$/.exec(s);
  if (!m) throw new Error(`Not an amount: "${input}"`);
  const frac = (m[3] ?? '').padEnd(2, '0');
  const v = BigInt(m[2]) * 100n + BigInt(frac);
  return m[1] === '-' ? -v : v;
}

export function toDecimal(p: Paise): string {
  const neg = p < 0n; const a = neg ? -p : p;
  return `${neg ? '-' : ''}${a / 100n}.${(a % 100n).toString().padStart(2, '0')}`;
}

/** Indian digit grouping, e.g. 1,23,456.50 */
export function formatINR(p: Paise): string {
  const neg = p < 0n; const a = neg ? -p : p;
  const whole = (a / 100n).toString(); const frac = (a % 100n).toString().padStart(2, '0');
  const last3 = whole.slice(-3); const rest = whole.slice(0, -3);
  const grouped = rest ? rest.replace(/\B(?=(\d{2})+(?!\d))/g, ',') + ',' + last3 : last3;
  return `${neg ? '-' : ''}₹${grouped}.${frac}`;
}

/** quantity may have up to 3 decimals; result is rounded half up to the paisa. */
export function lineAmount(unitPrice: Paise, quantity: string): Paise {
  const m = /^(\d+)(?:\.(\d{1,3}))?$/.exec(quantity.trim());
  if (!m) throw new Error(`Not a quantity: "${quantity}"`);
  const milli = BigInt(m[1]) * 1000n + BigInt((m[2] ?? '').padEnd(3, '0'));
  const num = unitPrice * milli;
  return (num + 500n) / 1000n;
}
