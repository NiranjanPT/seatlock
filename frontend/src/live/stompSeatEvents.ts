import { Client, ReconnectionTimeMode } from '@stomp/stompjs';
import type { SeatEventType, SeatUpdate } from '../api/bookingApi';
import { getValidAccessToken } from '../api/refresh';
import type { SeatEventsSource } from './seatEvents';

/** booking-service's broker heart-beat (P4): both sides send one every 10 s; a silent connection counts as dead. */
export const HEARTBEAT_MS = 10_000;
/** First reconnect after 1 s, then 2, 4, 8 … capped at 30 s (exponential backoff: a restarting server is not stormed) */
export const RECONNECT_DELAY_MS = 1_000;
export const MAX_RECONNECT_DELAY_MS = 30_000;
/** Give up on a handshake that hangs and let the backoff try again */
export const CONNECTION_TIMEOUT_MS = 10_000;

/** Same origin as the page (Vite proxy locally, nginx in containers): `wss:` when the page is `https:`. */
export function brokerUrl(location: Pick<Location, 'protocol' | 'host'> = window.location): string {
  return `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws`;
}

export function seatTopic(showId: string): string {
  // booking only accepts a lower-case UUID in the destination (P4)
  return `/topic/shows/${showId.toLowerCase()}/seats`;
}

const EVENT_TYPES: readonly SeatEventType[] = ['HELD', 'RELEASED', 'EXPIRED', 'BOOKED'];

const isString = (value: unknown): value is string => typeof value === 'string' && value.length > 0;

/** Parses one MESSAGE body; anything that is not a well-formed seat update is dropped (null). */
export function parseSeatUpdate(body: string): SeatUpdate | null {
  let value: unknown;
  try {
    value = JSON.parse(body);
  } catch {
    return null;
  }
  if (typeof value !== 'object' || value === null) return null;
  const v = value as Record<string, unknown>;
  const valid =
    isString(v.eventId) &&
    isString(v.showId) &&
    isString(v.holdId) &&
    isString(v.occurredAt) &&
    EVENT_TYPES.includes(v.status as SeatEventType) &&
    Array.isArray(v.seatIds) &&
    v.seatIds.every(isString) &&
    (v.heldUntil === null || v.heldUntil === undefined || isString(v.heldUntil));
  if (!valid) return null;
  return {
    eventId: v.eventId as string,
    showId: (v.showId as string).toLowerCase(),
    seatIds: v.seatIds as string[],
    status: v.status as SeatEventType,
    holdId: v.holdId as string,
    heldUntil: (v.heldUntil as string | null | undefined) ?? null,
    occurredAt: v.occurredAt as string,
  };
}

/**
 * STOMP over a native WebSocket to booking-service's `/ws` (through the gateway).
 *
 * - **Auth:** browsers cannot put headers on the WebSocket handshake, so booking checks the token in STOMP CONNECT.
 *   `beforeConnect` runs before *every* attempt and asks for a token valid for ≥ 30 s (refreshing single-flight if
 *   needed), so a reconnect an hour later still authenticates. If no token can be had, it connects without one: the
 *   server refuses, the socket closes and the backoff retries. (Throwing from `beforeConnect` would stop the
 *   reconnect loop for good in stompjs 7.)
 * - **Reconnect:** stompjs retries with exponential backoff. On top of that, the browser telling us the network is
 *   back (`online`) or the tab is visible again (laptop woke up) triggers an attempt at once, so "Live" returns
 *   without waiting up to 30 s.
 */
export const stompSeatEvents: SeatEventsSource = {
  connect(showId, handlers) {
    const destination = seatTopic(showId);
    const wantedShowId = showId.toLowerCase();
    let closed = false;
    // Between beforeConnect and the socket's open or close: an attempt is under way, don't start another
    let connecting = false;

    const client = new Client({
      brokerURL: brokerUrl(),
      heartbeatIncoming: HEARTBEAT_MS,
      heartbeatOutgoing: HEARTBEAT_MS,
      reconnectDelay: RECONNECT_DELAY_MS,
      reconnectTimeMode: ReconnectionTimeMode.EXPONENTIAL,
      maxReconnectDelay: MAX_RECONNECT_DELAY_MS,
      connectionTimeout: CONNECTION_TIMEOUT_MS,
      debug: () => {},
      beforeConnect: async (stomp) => {
        connecting = true;
        try {
          stomp.connectHeaders = { Authorization: `Bearer ${await getValidAccessToken()}` };
        } catch {
          stomp.connectHeaders = {};
        }
      },
      onConnect: () => {
        connecting = false;
        if (closed) return;
        client.subscribe(destination, (message) => {
          const update = parseSeatUpdate(message.body);
          if (update && update.showId === wantedShowId && !closed) handlers.onEvent(update);
        });
        handlers.onLive();
      },
      // An ERROR frame (bad or expired token, forbidden destination) is followed by the server closing the socket
      onStompError: () => {
        if (!closed) handlers.onDown();
      },
      onWebSocketClose: () => {
        connecting = false;
        if (!closed) handlers.onDown();
      },
    });

    /** Skip the remaining backoff: deactivate (cancels the scheduled retry) and activate (connects now). */
    const reconnectNow = () => {
      if (closed || client.connected || connecting) return;
      void client.deactivate().then(() => {
        if (!closed) client.activate();
      });
    };
    const onVisibilityChange = () => {
      if (document.visibilityState === 'visible') reconnectNow();
    };
    window.addEventListener('online', reconnectNow);
    document.addEventListener('visibilitychange', onVisibilityChange);

    client.activate();

    return () => {
      closed = true;
      window.removeEventListener('online', reconnectNow);
      document.removeEventListener('visibilitychange', onVisibilityChange);
      void client.deactivate();
    };
  },
};
