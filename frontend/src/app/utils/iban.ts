export function normalizeIban(raw: string): string {
  return (raw ?? '').replace(/\s+/g, '').toUpperCase();
}

export function isValidIban(raw: string): boolean {
  const iban = normalizeIban(raw);
  if (!/^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$/.test(iban)) {
    return false;
  }
  if (iban.startsWith('DE') && iban.length !== 22) {
    return false;
  }
  const rearranged = iban.slice(4) + iban.slice(0, 4);
  let remainder = 0;
  for (let i = 0; i < rearranged.length; i++) {
    const ch = rearranged.charCodeAt(i);
    if (ch >= 48 && ch <= 57) {
      remainder = (remainder * 10 + (ch - 48)) % 97;
    } else if (ch >= 65 && ch <= 90) {
      const value = ch - 55;
      remainder = (remainder * 100 + value) % 97;
    } else {
      return false;
    }
  }
  return remainder === 1;
}

export function formatEur(amount: number | string | null | undefined): string {
  const num = typeof amount === 'number' ? amount : Number(amount ?? 0);
  return new Intl.NumberFormat('de-DE', {
    style: 'currency',
    currency: 'EUR',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(Number.isFinite(num) ? num : 0);
}

export function maskIbanDisplay(raw: string): string {
  const clean = normalizeIban(raw);
  if (clean.length < 8) {
    return '****';
  }
  const combined = clean.slice(0, 4) + '*'.repeat(clean.length - 8) + clean.slice(-4);
  return combined.replace(/(.{4})/g, '$1 ').trim();
}
