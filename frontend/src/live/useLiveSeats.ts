import { useContext, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { getSeatMap, type SeatUpdate } from '../api/bookingApi';
import { SeatEventsContext } from './seatEvents';
import { createLiveSeatsStore, type LiveSeatsState } from './seatState';

export type ConnectionStatus = 'connecting' | 'live' | 'reconnecting';

/** Snapshot fetch retries (1 s, 2 s) before the page shows an error with "Try again". */
const SNAPSHOT_ATTEMPTS = 3;
/**
 * If the WebSocket cannot connect at all (a proxy that blocks it), still show the seats after this long, marked as
 * not live, rather than a spinner forever. The next successful connect fetches a fresh snapshot anyway.
 */
export const SNAPSHOT_WITHOUT_LIVE_AFTER_MS = 4_000;

export interface LiveSeatsOptions {
  /** Only when authenticated: anonymous visitors open no socket and request no seats */
  enabled: boolean;
  /** Called after every change: a snapshot was applied, or an update (passed along) changed a seat */
  onChange?: (state: LiveSeatsState, update?: SeatUpdate) => void;
}

/**
 * A show's seat states, kept live: subscribe first, then fetch the snapshot, buffer updates that arrive meanwhile
 * (seatState.ts explains why that is race-free), and fetch a new snapshot after every reconnect, because updates sent
 * while the connection was down are gone (Redis pub/sub and the simple broker keep no history, P4).
 */
export function useLiveSeats(showId: string, { enabled, onChange }: LiveSeatsOptions) {
  const source = useContext(SeatEventsContext);
  const [store] = useState(createLiveSeatsStore);
  const state = useSyncExternalStore(store.subscribe, store.getState);
  const [connection, setConnection] = useState<ConnectionStatus>('connecting');
  const [loadError, setLoadError] = useState<unknown>(null);
  const onChangeRef = useRef(onChange);
  const reloadRef = useRef<() => void>(() => {});

  useEffect(() => {
    onChangeRef.current = onChange;
  });

  useEffect(() => {
    if (!enabled) return;
    let cancelled = false;
    let wasLive = false;
    let generation = 0;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;

    const loadSnapshot = async (attempt = 1) => {
      const mine = ++generation; // a newer request (reconnect, refresh) supersedes this one
      clearTimeout(retryTimer);
      store.dispatch({ type: 'snapshotRequested' });
      try {
        const snapshot = await getSeatMap(showId);
        if (cancelled || mine !== generation) return;
        store.dispatch({ type: 'snapshotLoaded', snapshot });
        setLoadError(null);
        onChangeRef.current?.(store.getState());
      } catch (error) {
        if (cancelled || mine !== generation) return;
        if (attempt < SNAPSHOT_ATTEMPTS) {
          retryTimer = setTimeout(() => void loadSnapshot(attempt + 1), 1000 * 2 ** (attempt - 1));
        } else {
          setLoadError(error);
        }
      }
    };
    reloadRef.current = () => void loadSnapshot();

    const fallback = setTimeout(() => {
      if (!wasLive && !cancelled) void loadSnapshot();
    }, SNAPSHOT_WITHOUT_LIVE_AFTER_MS);

    const disconnect = source.connect(showId, {
      onLive: () => {
        if (cancelled) return;
        wasLive = true;
        setConnection('live');
        // Subscribed: now the snapshot (missed updates while down are in it)
        void loadSnapshot();
      },
      onDown: () => {
        if (cancelled) return;
        setConnection(wasLive ? 'reconnecting' : 'connecting');
      },
      onEvent: (update) => {
        if (cancelled) return;
        if (store.dispatch({ type: 'event', update }) && store.getState().phase === 'ready') {
          onChangeRef.current?.(store.getState(), update);
        }
      },
    });

    return () => {
      cancelled = true;
      clearTimeout(retryTimer);
      clearTimeout(fallback);
      reloadRef.current = () => {};
      disconnect();
    };
  }, [enabled, showId, source, store]);

  return {
    state,
    connection,
    loadError,
    /** Fetch a fresh snapshot now (after a hold expired or a 409), keeping live updates flowing */
    refresh: () => reloadRef.current(),
  };
}
