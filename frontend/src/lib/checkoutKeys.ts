import type { PaymentSimulation } from '../api/bookingApi';

/**
 * Idempotency keys for checkout, one per attempt, kept in sessionStorage under the hold's id.
 *
 * Why stored: a double click, a retry after a network error, or a reload in the middle of paying must send the *same*
 * key, so booking-service replays its first answer instead of charging again. An in-memory key would be lost on
 * reload. Why sessionStorage: per tab and gone when the tab closes; the key is not a secret (it only works with the
 * user's own token), unlike the access token, which stays in memory.
 *
 * "One attempt" = one hold + one choice. Choosing the other demo button after an attempt is a new request, so it gets
 * a new key (the same key with a different body would be a 422 `idempotency-key-reused`); the hold itself can only be
 * paid once, so that can never charge twice either.
 */

interface Entry {
  key: string;
  simulate: PaymentSimulation;
  createdAt: number;
}

const PREFIX = 'seatlock.checkout.';
/** booking-service keeps idempotency keys for 24 h; older entries are useless */
const RETENTION_MS = 24 * 60 * 60 * 1000;

/** Fallback when sessionStorage is unavailable (some privacy modes throw on access). */
const memory = new Map<string, string>();

function storage(): Pick<Storage, 'getItem' | 'setItem' | 'removeItem'> {
  try {
    const store = window.sessionStorage;
    const probe = `${PREFIX}probe`;
    store.setItem(probe, '1');
    store.removeItem(probe);
    return store;
  } catch {
    return {
      getItem: (k) => memory.get(k) ?? null,
      setItem: (k, v) => void memory.set(k, v),
      removeItem: (k) => void memory.delete(k),
    };
  }
}

function read(holdId: string): Entry | null {
  try {
    const raw = storage().getItem(PREFIX + holdId);
    const entry = raw ? (JSON.parse(raw) as Entry) : null;
    return entry && typeof entry.key === 'string' ? entry : null;
  } catch {
    return null;
  }
}

function prune(now: number) {
  try {
    const store = window.sessionStorage;
    for (let i = store.length - 1; i >= 0; i--) {
      const name = store.key(i);
      if (!name?.startsWith(PREFIX)) continue;
      const entry = JSON.parse(store.getItem(name) ?? 'null') as Entry | null;
      if (!entry || now - entry.createdAt > RETENTION_MS) store.removeItem(name);
    }
  } catch {
    // nothing to prune without sessionStorage
  }
}

/** The key for this attempt: the stored one for the same hold and choice, otherwise a new one (stored). */
export function checkoutKeyFor(holdId: string, simulate: PaymentSimulation, now = Date.now()): string {
  prune(now);
  const existing = read(holdId);
  if (existing && existing.simulate === simulate) return existing.key;
  const entry: Entry = { key: crypto.randomUUID(), simulate, createdAt: now };
  storage().setItem(PREFIX + holdId, JSON.stringify(entry));
  return entry.key;
}

/** Forget a key the server refused as reused (422), so the next click starts a clean attempt. */
export function forgetCheckoutKey(holdId: string): void {
  storage().removeItem(PREFIX + holdId);
}
