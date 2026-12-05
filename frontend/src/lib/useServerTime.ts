import { useEffect, useRef, useState } from 'react';
import { serverNow } from './serverClock';

/** The server's clock (serverClock.ts), refreshed every `intervalMs`; render code must not read clocks itself. */
export function useServerNow(intervalMs: number): number {
  const [now, setNow] = useState(serverNow);
  useEffect(() => {
    const timer = setInterval(() => setNow(serverNow()), intervalMs);
    return () => clearInterval(timer);
  }, [intervalMs]);
  return now;
}

/**
 * Seconds left until `expiresAt` (an `Instant` from the server), on the server's clock, ticking every second. Calls
 * `onExpire` once when it reaches 0. Null without a deadline.
 *
 * The deadline is the server's, and so is the clock: a client clock that is minutes off still counts down the real 5
 * minutes. A local `setTimeout(300_000)` would also drift while the tab sleeps; this recomputes from the clock on
 * every tick instead.
 */
export function useCountdown(expiresAt: string | null, onExpire?: () => void): number | null {
  const [now, setNow] = useState(serverNow);
  const onExpireRef = useRef(onExpire);

  useEffect(() => {
    onExpireRef.current = onExpire;
  });

  useEffect(() => {
    if (!expiresAt) return;
    const deadline = Date.parse(expiresAt);
    let fired = false;
    const tick = () => {
      const current = serverNow();
      setNow(current);
      if (!fired && current >= deadline) {
        fired = true;
        clearInterval(timer);
        onExpireRef.current?.();
      }
    };
    const first = setTimeout(tick, 0); // pick up the current time at once, not 1 s late
    const timer = setInterval(tick, 1000);
    return () => {
      clearTimeout(first);
      clearInterval(timer);
    };
  }, [expiresAt]);

  if (!expiresAt) return null;
  return Math.max(0, Math.ceil((Date.parse(expiresAt) - now) / 1000));
}

/** `275` → `4:35`. */
export function formatCountdown(seconds: number): string {
  const minutes = Math.floor(seconds / 60);
  return `${minutes}:${String(seconds % 60).padStart(2, '0')}`;
}
