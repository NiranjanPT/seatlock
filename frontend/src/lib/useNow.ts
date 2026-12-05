import { useEffect, useState } from 'react';

/**
 * The current time, refreshed every `intervalMs`. Render code must not call `Date.now()` (impure: React may render
 * twice and get two answers); this hook reads the clock in state and updates it on a timer, so time-based views
 * (hiding shows that have started) stay right while the page is open.
 */
export function useNow(intervalMs = 30_000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [intervalMs]);
  return now;
}
