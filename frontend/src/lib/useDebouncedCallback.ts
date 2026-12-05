import { useCallback, useEffect, useRef } from 'react';

/**
 * Returns `[run, cancel]`: `run(...args)` calls `fn` once calls have stopped for `delayMs` (one search per pause in
 * typing, not one per keystroke); `cancel()` drops a pending call. The pending call is also dropped on unmount.
 *
 * Event-driven on purpose: the alternative, a debounced *value* synced to the URL in an effect, would also fire when
 * the URL changes on Back/Forward and push the old search term straight back.
 *
 * `fn` may change on every render; the delayed call always runs the latest one (it reads a ref).
 */
export function useDebouncedCallback<A extends unknown[]>(
  fn: (...args: A) => void,
  delayMs = 300,
): [run: (...args: A) => void, cancel: () => void] {
  const latest = useRef(fn);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  useEffect(() => {
    latest.current = fn;
  });

  const cancel = useCallback(() => {
    clearTimeout(timer.current);
    timer.current = undefined;
  }, []);

  const run = useCallback(
    (...args: A) => {
      clearTimeout(timer.current);
      timer.current = setTimeout(() => {
        timer.current = undefined;
        latest.current(...args);
      }, delayMs);
    },
    [delayMs],
  );

  useEffect(() => cancel, [cancel]);

  return [run, cancel];
}
