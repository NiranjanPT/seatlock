/**
 * The server's clock, estimated from the HTTP `Date` header of API responses.
 *
 * Why: a hold's countdown must end when the *server* releases the seats (`expiresAt` is server time). A laptop clock
 * that is 3 minutes fast would otherwise show 2:00 left on a fresh 5-minute hold, or a slow one would show time that
 * no longer exists. So the countdown uses `serverNow()`, not `Date.now()`.
 *
 * How (the idea behind NTP, simplified): a response stamped `Date: D` was produced somewhere between sending the
 * request (`sentAt`) and receiving the response (`receivedAt`). The best guess is the midpoint, so
 * `offset = D - (sentAt + receivedAt) / 2`. `Date` has whole seconds only (truncated), so +500 ms centres it. The
 * uncertainty is ±(0.5 s + round trip / 2), so the sample with the shortest round trip is the most trustworthy one.
 */

interface Sample {
  offsetMs: number;
  roundTripMs: number;
}

/** Recent samples only: if the client clock is adjusted (NTP, sleep), old samples age out quickly. */
const MAX_SAMPLES = 8;
const samples: Sample[] = [];

/** Records one response's `Date` header. Ignores a missing or unparseable header. */
export function recordServerDate(dateHeader: unknown, sentAt: number, receivedAt: number): void {
  if (typeof dateHeader !== 'string') return;
  const serverMs = Date.parse(dateHeader);
  if (Number.isNaN(serverMs) || receivedAt < sentAt) return;
  samples.push({
    offsetMs: serverMs + 500 - (sentAt + receivedAt) / 2,
    roundTripMs: receivedAt - sentAt,
  });
  if (samples.length > MAX_SAMPLES) samples.shift();
}

/** Server time minus client time in ms, from the shortest-round-trip sample; 0 until a response with `Date` arrived. */
export function serverOffsetMs(): number {
  let best: Sample | undefined;
  for (const sample of samples) {
    if (!best || sample.roundTripMs <= best.roundTripMs) best = sample;
  }
  return best ? Math.round(best.offsetMs) : 0;
}

/** The current time on the server's clock, epoch ms. */
export function serverNow(): number {
  return Date.now() + serverOffsetMs();
}

/** Tests only. */
export function resetServerClock(): void {
  samples.length = 0;
}
