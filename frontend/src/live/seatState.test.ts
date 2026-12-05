import { describe, expect, it } from 'vitest';
import type { SeatMap, SeatUpdate } from '../api/bookingApi';
import {
  SEEN_EVENT_LIMIT,
  createLiveSeatsStore,
  initialLiveSeatsState,
  instantToMicros,
  isSelectable,
  liveSeatsReducer,
  seatViewOf,
  type LiveSeatsState,
} from './seatState';

const SHOW = '01937a6e-0000-7000-9000-000000000001';
const HOLD_X = '0193aaaa-0000-7000-8000-00000000000x';
const HOLD_Y = '0193aaaa-0000-7000-8000-00000000000y';

function snapshot(overrides: Partial<Record<string, SeatMap['seats'][number]['status']>> = {}): SeatMap {
  return {
    showId: SHOW,
    maxSeatsPerHold: 6,
    seats: ['A1', 'A2', 'A3'].map((seatId) => ({
      seatId,
      category: 'SILVER' as const,
      status: overrides[seatId] ?? 'AVAILABLE',
      heldUntil: overrides[seatId] === 'HELD' ? '2026-12-05T10:05:00Z' : null,
    })),
  };
}

let eventCounter = 0;
function update(
  status: SeatUpdate['status'],
  seatIds: string[],
  occurredAt: string,
  holdId = HOLD_X,
): SeatUpdate {
  eventCounter += 1;
  return {
    eventId: `evt-${eventCounter}`,
    showId: SHOW,
    seatIds,
    status,
    holdId,
    heldUntil: status === 'HELD' ? '2026-12-05T10:05:00Z' : null,
    occurredAt,
  };
}

function ready(snap = snapshot()): LiveSeatsState {
  const requested = liveSeatsReducer(initialLiveSeatsState, { type: 'snapshotRequested' });
  return liveSeatsReducer(requested, { type: 'snapshotLoaded', snapshot: snap });
}

const apply = (state: LiveSeatsState, ...updates: SeatUpdate[]) =>
  updates.reduce((s, u) => liveSeatsReducer(s, { type: 'event', update: u }), state);

describe('instantToMicros', () => {
  it('keeps microseconds and does not care how many trailing zeros Jackson dropped', () => {
    const base = Date.parse('2026-12-05T10:00:00Z') * 1000;
    expect(instantToMicros('2026-12-05T10:00:00Z')).toBe(base);
    expect(instantToMicros('2026-12-05T10:00:00.12Z')).toBe(base + 120_000);
    expect(instantToMicros('2026-12-05T10:00:00.123456Z')).toBe(base + 123_456);
    // Lexically "…:00Z" > "…:00.5Z" ('Z' sorts after '.'): a string compare would get this wrong
    expect(instantToMicros('2026-12-05T10:00:00Z')).toBeLessThan(instantToMicros('2026-12-05T10:00:00.5Z'));
    expect(instantToMicros('garbage')).toBeNaN();
  });
});

describe('liveSeatsReducer', () => {
  it('applies HELD, BOOKED, RELEASED and EXPIRED to exactly the seats named', () => {
    let state = ready();
    state = apply(state, update('HELD', ['A1', 'A2'], '2026-12-05T10:00:00.000001Z'));
    expect(state.seats.A1).toMatchObject({
      status: 'HELD',
      holdId: HOLD_X,
      heldUntil: '2026-12-05T10:05:00Z',
    });
    expect(state.seats.A3?.status).toBe('AVAILABLE');

    state = apply(state, update('BOOKED', ['A1'], '2026-12-05T10:00:01Z'));
    state = apply(state, update('RELEASED', ['A2'], '2026-12-05T10:00:02Z'));
    expect(state.seats.A1).toMatchObject({ status: 'BOOKED', heldUntil: null });
    expect(state.seats.A2).toMatchObject({ status: 'AVAILABLE', holdId: null });

    state = apply(state, update('HELD', ['A3'], '2026-12-05T10:00:03Z', HOLD_Y));
    state = apply(state, update('EXPIRED', ['A3'], '2026-12-05T10:00:04Z', HOLD_Y));
    expect(state.seats.A3?.status).toBe('AVAILABLE');
    expect(state.maxSeatsPerHold).toBe(6);
  });

  it('drops a duplicate eventId (redelivery) instead of applying it twice', () => {
    const held = update('HELD', ['A1'], '2026-12-05T10:00:00Z');
    const released = update('RELEASED', ['A1'], '2026-12-05T10:00:01Z');
    let state = apply(ready(), held, released);
    const before = state;
    state = apply(state, held); // the old HELD again
    expect(state).toBe(before);
    expect(state.seats.A1?.status).toBe('AVAILABLE');
  });

  it('ignores an update older than the last one applied to that seat (out-of-order delivery)', () => {
    const newer = update('BOOKED', ['A1'], '2026-12-05T10:00:00.000002Z');
    const older = update('RELEASED', ['A1', 'A2'], '2026-12-05T10:00:00.000001Z');
    const state = apply(ready(snapshot({ A2: 'HELD' })), newer, older);
    expect(state.seats.A1?.status).toBe('BOOKED'); // stale for A1
    expect(state.seats.A2?.status).toBe('AVAILABLE'); // A2 had no newer update: applied
  });

  it('ignores seats this show does not have', () => {
    const state = apply(ready(), update('HELD', ['Z9'], '2026-12-05T10:00:00Z'));
    expect(state.seats.Z9).toBeUndefined();
  });

  it('buffers updates while the snapshot is in flight and replays them on top of it, in order', () => {
    let state = liveSeatsReducer(initialLiveSeatsState, { type: 'snapshotRequested' });
    // Subscribed first; these arrive before the snapshot response
    state = apply(
      state,
      update('HELD', ['A1'], '2026-12-05T10:00:00Z'),
      update('RELEASED', ['A1'], '2026-12-05T10:00:01Z'),
      update('HELD', ['A2'], '2026-12-05T10:00:02Z', HOLD_Y),
    );
    expect(state.phase).toBe('buffering');
    expect(state.buffer).toHaveLength(3);
    expect(state.loaded).toBe(false);

    // The snapshot was read after the first two changes but before the third: it shows A1 free, A2 free
    state = liveSeatsReducer(state, { type: 'snapshotLoaded', snapshot: snapshot() });
    expect(state.phase).toBe('ready');
    expect(state.buffer).toHaveLength(0);
    expect(state.seats.A1?.status).toBe('AVAILABLE'); // HELD then RELEASED replayed: no flicker left
    expect(state.seats.A2).toMatchObject({ status: 'HELD', holdId: HOLD_Y }); // the change the snapshot missed
  });

  it('a reconnect buffers again and the new snapshot replaces what was missed while down', () => {
    let state = apply(ready(), update('HELD', ['A1'], '2026-12-05T10:00:00Z'));
    state = liveSeatsReducer(state, { type: 'snapshotRequested' });
    expect(state.phase).toBe('buffering');
    expect(state.seats.A1?.status).toBe('HELD'); // still drawn while the snapshot loads
    // While we were down A1 was booked and A3 held; neither update reached us
    state = liveSeatsReducer(state, {
      type: 'snapshotLoaded',
      snapshot: snapshot({ A1: 'BOOKED', A3: 'HELD' }),
    });
    expect(state.seats.A1?.status).toBe('BOOKED');
    expect(state.seats.A3?.status).toBe('HELD');
    // Asking again while a snapshot is in flight keeps the buffer
    const buffering = apply(
      liveSeatsReducer(state, { type: 'snapshotRequested' }),
      update('HELD', ['A2'], 'x'),
    );
    expect(liveSeatsReducer(buffering, { type: 'snapshotRequested' }).buffer).toHaveLength(1);
  });

  it('remembers a bounded number of event ids', () => {
    let state = ready();
    for (let i = 0; i < SEEN_EVENT_LIMIT + 5; i++) {
      state = apply(state, { ...update('HELD', ['A1'], '2026-12-05T10:00:00Z'), eventId: `e${i}` });
    }
    expect(state.seen).toHaveLength(SEEN_EVENT_LIMIT);
    expect(state.seen[0]).toBe('e5');
  });
});

describe('seat views', () => {
  const now = Date.parse('2026-12-05T10:01:00Z');
  const context = { selected: new Set(['A3']), myHold: null, now };

  it('recognises the viewer’s own hold by holdId, and by its seat list in a snapshot', () => {
    const state = apply(
      ready(snapshot({ A2: 'HELD' })),
      update('HELD', ['A1'], '2026-12-05T10:00:00Z', HOLD_X),
    );
    const mine = { ...context, myHold: { holdId: HOLD_X, seatIds: ['A1', 'A2'] } };
    expect(seatViewOf('A1', state.seats.A1, mine)).toBe('yours');
    expect(seatViewOf('A2', state.seats.A2, mine)).toBe('yours'); // snapshot: no holdId, the hold lists it
    expect(seatViewOf('A1', state.seats.A1, context)).toBe('held'); // someone else watching
    const otherHold = { ...context, myHold: { holdId: HOLD_Y, seatIds: ['A1'] } };
    expect(seatViewOf('A1', state.seats.A1, otherHold)).toBe('held'); // holdId says it is not ours
  });

  it('offers a seat again once its hold’s time is up, before the sweeper says EXPIRED', () => {
    const state = ready(snapshot({ A1: 'HELD' })); // heldUntil 10:05
    expect(seatViewOf('A1', state.seats.A1, context)).toBe('held');
    const later = { ...context, now: Date.parse('2026-12-05T10:05:00Z') };
    expect(seatViewOf('A1', state.seats.A1, later)).toBe('available');
    expect(isSelectable('A1', state.seats.A1, later)).toBe(true);
  });

  it('booked, selected and available', () => {
    const state = ready(snapshot({ A1: 'BOOKED' }));
    expect(seatViewOf('A1', state.seats.A1, context)).toBe('booked');
    expect(isSelectable('A1', state.seats.A1, context)).toBe(false);
    expect(seatViewOf('A3', state.seats.A3, context)).toBe('selected');
    expect(seatViewOf('A2', state.seats.A2, context)).toBe('available');
  });
});

describe('createLiveSeatsStore', () => {
  it('notifies subscribers only on a change and exposes the new state at once', () => {
    const store = createLiveSeatsStore();
    let calls = 0;
    const unsubscribe = store.subscribe(() => calls++);
    expect(store.dispatch({ type: 'snapshotRequested' })).toBe(true);
    expect(store.dispatch({ type: 'snapshotRequested' })).toBe(false); // no change
    store.dispatch({ type: 'snapshotLoaded', snapshot: snapshot() });
    expect(store.getState().phase).toBe('ready');
    expect(calls).toBe(2);
    unsubscribe();
    store.dispatch({ type: 'snapshotRequested' });
    expect(calls).toBe(2);
  });
});
