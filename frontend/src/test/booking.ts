import { delay, http, HttpResponse } from 'msw';
import type { Booking, Hold, SeatMap, SeatStatus, SeatUpdate } from '../api/bookingApi';
import type { LayoutSeat, ShowDetails } from '../api/catalogApi';
import { movieSummary } from './catalog';

/** Booking test data and MSW handlers for the seat page, checkout, tickets and My bookings. */

export const SHOW_ID = '01937a6e-0000-7000-9000-0000000000a1';
export const MY_HOLD_ID = '0193bbbb-0000-7000-8000-000000000001';
export const OTHER_HOLD_ID = '0193bbbb-0000-7000-8000-000000000002';
export const BOOKING_ID = '0193cccc-0000-7000-8000-000000000001';

/**
 * A small screen with the awkward parts of a real one:
 * - row A Silver, row B Gold: seats in columns 1, 2, 3, 5, 6 (column 4 is the aisle);
 * - grid row 3 is empty (a cross aisle);
 * - row C Recliner: two seats, columns 2 and 5.
 */
export function layoutSeats(): LayoutSeat[] {
  const seats: LayoutSeat[] = [];
  const cols = [1, 2, 3, 5, 6];
  for (const [rowLabel, gridRow, category] of [
    ['A', 1, 'SILVER'],
    ['B', 2, 'GOLD'],
  ] as const) {
    cols.forEach((gridCol, i) =>
      seats.push({ seatId: `${rowLabel}${i + 1}`, rowLabel, number: i + 1, gridRow, gridCol, category }),
    );
  }
  seats.push({ seatId: 'C1', rowLabel: 'C', number: 1, gridRow: 4, gridCol: 2, category: 'RECLINER' });
  seats.push({ seatId: 'C2', rowLabel: 'C', number: 2, gridRow: 4, gridCol: 5, category: 'RECLINER' });
  return seats;
}

export function showDetails(overrides: Partial<ShowDetails> = {}): ShowDetails {
  const seats = layoutSeats();
  return {
    id: SHOW_ID,
    startTime: '2026-12-06T14:00:00Z',
    endTime: '2026-12-06T16:46:00Z',
    movie: movieSummary({ title: 'Orbit Nine' }),
    theatre: { id: 't-1', name: 'Riverside Cinemas', city: 'Pune', address: '1 River Rd' },
    screen: { id: 's-1', name: 'Audi 1' },
    layout: { rows: 4, cols: 6, seatCount: seats.length, seats },
    prices: { SILVER: 150, GOLD: 250, RECLINER: 500 },
    ...overrides,
  };
}

type SeatOverride = SeatStatus | { status: SeatStatus; heldUntil: string | null };

/** The booking seat map for {@link layoutSeats}; everything AVAILABLE unless overridden. */
export function seatMap(overrides: Record<string, SeatOverride> = {}, maxSeatsPerHold = 4): SeatMap {
  return {
    showId: SHOW_ID,
    maxSeatsPerHold,
    seats: layoutSeats().map(({ seatId, category }) => {
      const override = overrides[seatId];
      const { status, heldUntil } =
        typeof override === 'object'
          ? override
          : {
              status: override ?? 'AVAILABLE',
              heldUntil: override === 'HELD' ? new Date(Date.now() + 240_000).toISOString() : null,
            };
      return { seatId, category, status, heldUntil };
    }),
  };
}

export function hold(overrides: Partial<Hold> = {}): Hold {
  return {
    holdId: MY_HOLD_ID,
    showId: SHOW_ID,
    seatIds: ['A1', 'A2'],
    amount: 300,
    status: 'ACTIVE',
    expiresAt: new Date(Date.now() + 300_000).toISOString(),
    ...overrides,
  };
}

let eventCounter = 0;

/** A live update with a fresh eventId and an occurredAt later than every earlier one. */
export function seatUpdate(
  overrides: Partial<SeatUpdate> & Pick<SeatUpdate, 'status' | 'seatIds'>,
): SeatUpdate {
  eventCounter += 1;
  return {
    eventId: `evt-${eventCounter}`,
    showId: SHOW_ID,
    holdId: OTHER_HOLD_ID,
    heldUntil: overrides.status === 'HELD' ? new Date(Date.now() + 300_000).toISOString() : null,
    occurredAt: new Date(Date.UTC(2026, 11, 5, 10, 0, 0, eventCounter)).toISOString(),
    ...overrides,
  };
}

export function booking(overrides: Partial<Booking> = {}): Booking {
  return {
    bookingId: BOOKING_ID,
    showId: SHOW_ID,
    holdId: MY_HOLD_ID,
    status: 'CONFIRMED',
    seatIds: ['A1', 'A2'],
    amount: 300,
    currency: 'INR',
    ticketCode: 'JQB8-DMBC-E50E-R11V',
    failureReason: null,
    refundStatus: 'NONE',
    movieId: '01937a6e-0000-7000-8000-000000000001',
    movieTitle: 'Orbit Nine',
    theatreName: 'Riverside Cinemas',
    screenName: 'Audi 1',
    city: 'Pune',
    showStartTime: '2026-12-06T14:00:00Z',
    createdAt: '2026-12-05T10:00:00Z',
    confirmedAt: '2026-12-05T10:00:01Z',
    cancelledAt: null,
    ...overrides,
  };
}

export function problem(status: number, slug: string, detail: string, extra: Record<string, unknown> = {}) {
  return HttpResponse.json(
    { type: `urn:seatlock:problem:${slug}`, title: slug, status, detail, ...extra },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
}

export interface SeatPageServer {
  /** Number of `GET /seats` requests so far */
  seatRequests: () => number;
}

/**
 * The seat page's three reads: the show (catalog), the seat map and the user's hold (booking). `seats` may be a
 * function, called per request, to change the snapshot between requests; `seatsDelay` holds the response back.
 */
export function seatPageHandlers({
  show = showDetails(),
  seats = () => seatMap(),
  myHold = null,
  myHoldHeaders = {},
}: {
  show?: ShowDetails;
  seats?: () => SeatMap | Promise<SeatMap>;
  myHold?: Hold | null;
  myHoldHeaders?: Record<string, string>;
} = {}) {
  let seatRequests = 0;
  const handlers = [
    http.get(`/api/v1/shows/${show.id}`, () => HttpResponse.json(show)),
    http.get(`/api/v1/shows/${show.id}/seats`, async () => {
      seatRequests += 1;
      return HttpResponse.json(await seats());
    }),
    http.get(`/api/v1/shows/${show.id}/holds/me`, () =>
      myHold
        ? HttpResponse.json(myHold, { headers: myHoldHeaders })
        : new HttpResponse(null, { status: 204, headers: myHoldHeaders }),
    ),
  ];
  return { handlers, seatRequests: () => seatRequests };
}

export { delay };
