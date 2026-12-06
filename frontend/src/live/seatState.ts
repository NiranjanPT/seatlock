import type { SeatMap, SeatStatus, SeatUpdate } from '../api/bookingApi';

/**
 * The live seat states of one show: a REST snapshot plus STOMP updates. Pure functions (no React), so the tricky
 * ordering rules are unit-tested directly.
 *
 * **The snapshot/event race.** The page subscribes first and fetches the snapshot second. Updates that arrive while the
 * snapshot is in flight are buffered (`phase: 'buffering'`) and applied on top of it once it arrives. Nothing is lost:
 * a change made before the subscription is in the snapshot; a change made after it is in the buffer.
 *
 * **Why replaying is safe.** Every update is an absolute assignment ("A7, A8 are now HELD by hold X until T",
 * "… AVAILABLE", "… BOOKED"), not a delta. Replaying one the snapshot already reflects changes nothing, and replaying
 * all of them in publish order ends in the newest state.
 *
 * **Stale updates.** Each seat remembers the `occurredAt` of the last update applied to it; an older one is ignored.
 * That covers two replicas committing A then B but publishing B first. `occurredAt` has microseconds and Jackson drops
 * trailing zeros (`…:00Z`, `…:00.12Z`), so it is parsed to a number, never compared as a string.
 *
 * **Duplicates.** Updates carry an `eventId`; one seen before is dropped.
 */

export interface SeatEntry {
  status: SeatStatus;
  /** For HELD/BOOKED from a live update; null from a snapshot (it never says whose hold it is) */
  holdId: string | null;
  heldUntil: string | null;
  /** `occurredAt` of the last update applied to this seat, in µs; null when it comes from the snapshot */
  lastAt: number | null;
}

export type LivePhase = 'idle' | 'buffering' | 'ready';

export interface LiveSeatsState {
  seats: Readonly<Record<string, SeatEntry>>;
  phase: LivePhase;
  /** A snapshot has been applied at least once (the map can be drawn) */
  loaded: boolean;
  maxSeatsPerHold: number | null;
  /** Updates received while a snapshot is in flight, in arrival order */
  buffer: readonly SeatUpdate[];
  /** Recently seen event ids, oldest first, bounded */
  seen: readonly string[];
}

export type LiveSeatsAction =
  | { type: 'snapshotRequested' }
  | { type: 'snapshotLoaded'; snapshot: SeatMap }
  | { type: 'event'; update: SeatUpdate };

/** How many event ids to remember for de-duplication: far more than can arrive within a redelivery window. */
export const SEEN_EVENT_LIMIT = 1000;

export const initialLiveSeatsState: LiveSeatsState = {
  seats: {},
  phase: 'idle',
  loaded: false,
  maxSeatsPerHold: null,
  buffer: [],
  seen: [],
};

/** An ISO-8601 instant (`2026-12-05T10:00:00.123456Z`) as microseconds since the epoch; NaN if malformed. */
export function instantToMicros(instant: string): number {
  const match = /^(.+?)(?:\.(\d+))?Z$/.exec(instant);
  if (!match) return Number.NaN;
  const seconds = Date.parse(`${match[1]}Z`);
  const micros = Number((match[2] ?? '').padEnd(6, '0').slice(0, 6));
  return seconds * 1000 + micros;
}

function remember(seen: readonly string[], eventId: string): readonly string[] {
  const next = [...seen, eventId];
  return next.length > SEEN_EVENT_LIMIT ? next.slice(next.length - SEEN_EVENT_LIMIT) : next;
}

function entryAfter(update: SeatUpdate, at: number): SeatEntry {
  switch (update.status) {
    case 'HELD':
      return { status: 'HELD', holdId: update.holdId, heldUntil: update.heldUntil, lastAt: at };
    case 'BOOKED':
      return { status: 'BOOKED', holdId: update.holdId, heldUntil: null, lastAt: at };
    case 'RELEASED':
    case 'EXPIRED':
      return { status: 'AVAILABLE', holdId: null, heldUntil: null, lastAt: at };
  }
}

/** Applies one update to the seats it names; seats unknown to this show and stale updates are skipped. */
function applyUpdate(
  seats: Readonly<Record<string, SeatEntry>>,
  update: SeatUpdate,
): Readonly<Record<string, SeatEntry>> {
  const at = instantToMicros(update.occurredAt);
  let next: Record<string, SeatEntry> | null = null;
  for (const seatId of update.seatIds) {
    const current = seats[seatId];
    if (!current) continue;
    if (current.lastAt !== null && !(at >= current.lastAt)) continue; // older than what we have (or NaN)
    next ??= { ...seats };
    next[seatId] = entryAfter(update, at);
  }
  return next ?? seats;
}

function fromSnapshot(snapshot: SeatMap): Record<string, SeatEntry> {
  const seats: Record<string, SeatEntry> = {};
  for (const seat of snapshot.seats) {
    seats[seat.seatId] = { status: seat.status, holdId: null, heldUntil: seat.heldUntil, lastAt: null };
  }
  return seats;
}

export function liveSeatsReducer(state: LiveSeatsState, action: LiveSeatsAction): LiveSeatsState {
  switch (action.type) {
    case 'snapshotRequested':
      // Keep showing the current seats; collect updates until the new snapshot is in
      return state.phase === 'buffering' ? state : { ...state, phase: 'buffering', buffer: [] };
    case 'snapshotLoaded': {
      // An arrow, not `reduce(applyUpdate, ...)`: reduce passes (acc, item, index, array), so a parameter added to
      // applyUpdate later would silently receive the index (Sonar typescript:S7727)
      const seats = state.buffer.reduce(
        (acc, update) => applyUpdate(acc, update),
        fromSnapshot(action.snapshot),
      );
      return {
        ...state,
        seats,
        phase: 'ready',
        loaded: true,
        maxSeatsPerHold: action.snapshot.maxSeatsPerHold,
        buffer: [],
      };
    }
    case 'event': {
      const { update } = action;
      if (state.seen.includes(update.eventId)) return state;
      const seen = remember(state.seen, update.eventId);
      if (state.phase !== 'ready') return { ...state, seen, buffer: [...state.buffer, update] };
      return { ...state, seen, seats: applyUpdate(state.seats, update) };
    }
  }
}

/**
 * A tiny external store around the reducer (read with `useSyncExternalStore`). Unlike `useReducer`, the caller sees
 * the new state right after `dispatch`, which the seat page needs to react to "a seat you selected was just taken".
 */
export function createLiveSeatsStore() {
  let state = initialLiveSeatsState;
  const listeners = new Set<() => void>();
  return {
    getState: () => state,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    /** @returns whether the state changed */
    dispatch(action: LiveSeatsAction): boolean {
      const next = liveSeatsReducer(state, action);
      if (next === state) return false;
      state = next;
      listeners.forEach((listener) => listener());
      return true;
    },
  };
}

export type LiveSeatsStore = ReturnType<typeof createLiveSeatsStore>;

/** What the seat map draws for one seat, from the viewer's point of view. */
export type SeatView = 'available' | 'selected' | 'yours' | 'held' | 'booked';

export interface ViewContext {
  selected: ReadonlySet<string>;
  /** The viewer's running hold for this show, if any */
  myHold: { holdId: string; seatIds: readonly string[] } | null;
  /** Server time, epoch ms (serverClock.ts) */
  now: number;
}

/**
 * - BOOKED → booked.
 * - HELD by the viewer's hold → yours. A snapshot does not say whose hold a seat is in, so the hold's seat list
 *   decides; a live update has the holdId.
 * - HELD by anyone else → held, **unless its time is up**: the server lets a new hold take over an expired seat even
 *   before the sweeper (every 10 s) announces EXPIRED, so the seat is offered again right away.
 * - Otherwise available or selected.
 */
export function seatViewOf(seatId: string, entry: SeatEntry | undefined, context: ViewContext): SeatView {
  if (entry?.status === 'BOOKED') return 'booked';
  if (entry?.status === 'HELD') {
    const { myHold } = context;
    if (
      myHold &&
      myHold.seatIds.includes(seatId) &&
      (entry.holdId === null || entry.holdId === myHold.holdId)
    ) {
      return 'yours';
    }
    const expired = entry.heldUntil !== null && Date.parse(entry.heldUntil) <= context.now;
    if (!expired) return 'held';
  }
  return context.selected.has(seatId) ? 'selected' : 'available';
}

/** Can the viewer pick this seat now? (Available, or held by someone whose time is up.) */
export function isSelectable(seatId: string, entry: SeatEntry | undefined, context: ViewContext): boolean {
  const view = seatViewOf(seatId, entry, context);
  return view === 'available' || view === 'selected';
}
