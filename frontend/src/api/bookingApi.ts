import type { Page, SeatCategory } from './catalogApi';
import { api } from './client';

/**
 * booking-service's API (every call needs a token). The types mirror the records in com.seatlock.booking.api.dto
 * exactly; Java `UUID` and `Instant` arrive as strings, `BigDecimal` amounts as JSON numbers.
 */

export type SeatStatus = 'AVAILABLE' | 'HELD' | 'BOOKED';

/** `SeatResponse`: one seat's live state. Who holds a seat is never exposed. */
export interface SeatState {
  seatId: string;
  category: SeatCategory;
  status: SeatStatus;
  /** When a HELD seat's hold runs out; null otherwise */
  heldUntil: string | null;
}

/** `SeatMapResponse`: every seat of a show in layout order, plus the per-hold limit. */
export interface SeatMap {
  showId: string;
  maxSeatsPerHold: number;
  seats: SeatState[];
}

export type HoldStatus = 'ACTIVE' | 'RELEASED' | 'EXPIRED' | 'CONVERTED';

/** `HoldResponse` */
export interface Hold {
  holdId: string;
  showId: string;
  /** In layout order */
  seatIds: string[];
  /** INR, fixed when the hold was made */
  amount: number;
  status: HoldStatus;
  /** The server's deadline; the countdown runs against it with the server's clock (see serverClock.ts) */
  expiresAt: string;
}

/** `SeatEventType`: RELEASED and EXPIRED both mean "available again". */
export type SeatEventType = 'HELD' | 'RELEASED' | 'EXPIRED' | 'BOOKED';

/** `SeatUpdateMessage`: one live update on STOMP `/topic/shows/{showId}/seats`. */
export interface SeatUpdate {
  eventId: string;
  showId: string;
  seatIds: string[];
  status: SeatEventType;
  /** The hold the change belongs to: how a browser recognises its own seats */
  holdId: string;
  heldUntil: string | null;
  /** Server time of the change, microsecond precision */
  occurredAt: string;
}

export type BookingStatus = 'PENDING_PAYMENT' | 'CONFIRMED' | 'FAILED' | 'CANCELLED';
export type FailureReason = 'PAYMENT_DECLINED' | 'PAYMENT_ERROR' | 'HOLD_LOST' | 'ABANDONED';
export type RefundStatus = 'NONE' | 'PENDING' | 'REFUNDED';

/** `BookingResponse` */
export interface Booking {
  bookingId: string;
  showId: string;
  holdId: string;
  status: BookingStatus;
  seatIds: string[];
  amount: number;
  currency: string;
  /** Present once CONFIRMED (kept when CANCELLED) */
  ticketCode: string | null;
  failureReason: FailureReason | null;
  refundStatus: RefundStatus;
  movieId: string;
  movieTitle: string;
  theatreName: string;
  screenName: string;
  city: string;
  showStartTime: string;
  createdAt: string;
  confirmedAt: string | null;
  cancelledAt: string | null;
}

/** Demo only: asks the mock payment provider to approve or decline (`CheckoutRequest.simulate`). */
export type PaymentSimulation = 'SUCCESS' | 'FAILURE';

export const IDEMPOTENCY_KEY_HEADER = 'Idempotency-Key';

/** Query keys, all under `['booking']`. */
export const bookingKeys = {
  all: ['booking'] as const,
  myHold: (showId: string) => [...bookingKeys.all, 'hold', showId, 'me'] as const,
  booking: (id: string) => [...bookingKeys.all, 'booking', id] as const,
  myBookings: (page: number) => [...bookingKeys.all, 'mine', page] as const,
  allMine: () => [...bookingKeys.all, 'mine'] as const,
};

/** Bookings per page on My bookings. */
export const MY_BOOKINGS_PAGE_SIZE = 10;

const showPath = (showId: string) => `/shows/${encodeURIComponent(showId)}`;

export async function getSeatMap(showId: string): Promise<SeatMap> {
  const { data } = await api.get<SeatMap>(`${showPath(showId)}/seats`);
  return data;
}

/** The caller's running hold for the show, or null (the API answers 204 when there is none). */
export async function getMyHold(showId: string): Promise<Hold | null> {
  const response = await api.get<Hold | ''>(`${showPath(showId)}/holds/me`);
  return response.status === 204 || !response.data ? null : response.data;
}

export async function createHold(showId: string, seatIds: string[]): Promise<Hold> {
  const { data } = await api.post<Hold>(`${showPath(showId)}/holds`, { seatIds });
  return data;
}

/** Idempotent on the server: releasing a hold that already ended is 204 too. */
export async function releaseHold(showId: string, holdId: string): Promise<void> {
  await api.delete(`${showPath(showId)}/holds/${encodeURIComponent(holdId)}`);
}

export interface CheckoutResult {
  booking: Booking;
  /** True when the server returned the stored answer of an earlier request with the same Idempotency-Key */
  replayed: boolean;
}

/**
 * Pays for a hold (the checkout saga). `idempotencyKey` must be the same for every retry of one attempt: the server
 * then replays the first answer instead of charging again.
 */
export async function checkout(
  holdId: string,
  simulate: PaymentSimulation,
  idempotencyKey: string,
): Promise<CheckoutResult> {
  const response = await api.post<Booking>(
    '/bookings',
    { holdId, simulate },
    { headers: { [IDEMPOTENCY_KEY_HEADER]: idempotencyKey } },
  );
  return { booking: response.data, replayed: response.headers['idempotent-replayed'] === 'true' };
}

export async function getBooking(id: string): Promise<Booking> {
  const { data } = await api.get<Booking>(`/bookings/${encodeURIComponent(id)}`);
  return data;
}

/** `page` is 0-based, as the API expects; newest first. */
export async function getMyBookings(page: number): Promise<Page<Booking>> {
  const { data } = await api.get<Page<Booking>>('/bookings/me', {
    params: { page, size: MY_BOOKINGS_PAGE_SIZE },
  });
  return data;
}

export async function cancelBooking(id: string): Promise<Booking> {
  const { data } = await api.post<Booking>(`/bookings/${encodeURIComponent(id)}/cancel`);
  return data;
}
