import { act } from '@testing-library/react';
import type { SeatUpdate } from '../api/bookingApi';
import type { SeatEventHandlers, SeatEventsSource } from '../live/seatEvents';

interface FakeConnection {
  showId: string;
  handlers: SeatEventHandlers;
  open: boolean;
}

/**
 * A stand-in for the STOMP connection: the test plays the broker. `goLive()` = connected and subscribed,
 * `drop()` = the socket closed, `emit()` = an update arrived.
 */
export function createFakeSeatEvents() {
  const connections: FakeConnection[] = [];
  const source: SeatEventsSource = {
    connect(showId, handlers) {
      const connection = { showId, handlers, open: true };
      connections.push(connection);
      return () => {
        connection.open = false;
      };
    },
  };
  const current = () => {
    const open = connections.filter((c) => c.open).at(-1);
    if (!open) throw new Error('No open seat-events connection');
    return open;
  };
  return {
    source,
    connections,
    isConnected: () => connections.some((c) => c.open),
    goLive: () => act(() => current().handlers.onLive()),
    drop: () => act(() => current().handlers.onDown()),
    emit: (update: SeatUpdate) => act(() => current().handlers.onEvent(update)),
  };
}

export type FakeSeatEvents = ReturnType<typeof createFakeSeatEvents>;
