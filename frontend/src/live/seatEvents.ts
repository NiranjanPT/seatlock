import { createContext } from 'react';
import type { SeatUpdate } from '../api/bookingApi';
import { stompSeatEvents } from './stompSeatEvents';

/** What a live seat-update connection reports to the seat page. */
export interface SeatEventHandlers {
  /** Connected and subscribed (first time and after every reconnect): the page now fetches a fresh snapshot */
  onLive(): void;
  /** The connection dropped; it reconnects by itself (backoff, or at once when the network/tab comes back) */
  onDown(): void;
  /** One seat update for this show, already parsed and checked */
  onEvent(update: SeatUpdate): void;
}

/**
 * The seam between the seat page and the transport. The real one is STOMP over WebSocket (stompSeatEvents.ts);
 * tests pass a fake through {@link SeatEventsContext}, so they drive "live", "down" and events directly instead of
 * running a broker.
 *
 * @returns a function that disconnects (called on unmount / navigation)
 */
export interface SeatEventsSource {
  connect(showId: string, handlers: SeatEventHandlers): () => void;
}

export const SeatEventsContext = createContext<SeatEventsSource>(stompSeatEvents);
