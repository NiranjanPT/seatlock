import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { SeatEventHandlers } from './seatEvents';

/** A stand-in for @stomp/stompjs' Client: records its configuration and lets the test play the broker. */
const fake = vi.hoisted(() => {
  class FakeClient {
    static instances: FakeClient[] = [];
    connected = false;
    connectHeaders: Record<string, string> = {};
    subscriptions: { destination: string; callback: (message: { body: string }) => void }[] = [];
    activate = vi.fn();
    deactivate = vi.fn(() => Promise.resolve());
    [key: string]: unknown;
    constructor(config: Record<string, unknown>) {
      Object.assign(this, config);
      FakeClient.instances.push(this);
    }
    subscribe(destination: string, callback: (message: { body: string }) => void) {
      this.subscriptions.push({ destination, callback });
    }
    // The callbacks stompSeatEvents configures
    declare beforeConnect: (client: FakeClient) => Promise<void>;
    declare onConnect: () => void;
    declare onWebSocketClose: () => void;
    declare onStompError: () => void;
  }
  return { FakeClient, getValidAccessToken: vi.fn<() => Promise<string>>() };
});

vi.mock('@stomp/stompjs', () => ({
  Client: fake.FakeClient,
  ReconnectionTimeMode: { LINEAR: 0, EXPONENTIAL: 1 },
}));
vi.mock('../api/refresh', () => ({ getValidAccessToken: fake.getValidAccessToken }));

const { brokerUrl, parseSeatUpdate, stompSeatEvents, seatTopic } = await import('./stompSeatEvents');

const SHOW = '01937A6E-0000-7000-9000-000000000001'; // upper case on purpose: the topic must be lower case
const update = {
  eventId: 'e1',
  showId: SHOW.toLowerCase(),
  seatIds: ['A1'],
  status: 'HELD',
  holdId: 'h1',
  heldUntil: '2026-12-05T10:05:00Z',
  occurredAt: '2026-12-05T10:00:00.123456Z',
};

let handlers: { [K in keyof SeatEventHandlers]: ReturnType<typeof vi.fn> };
let disconnect: () => void;

function client() {
  return fake.FakeClient.instances.at(-1)!;
}

beforeEach(() => {
  fake.FakeClient.instances = [];
  fake.getValidAccessToken.mockReset().mockResolvedValue('token-1');
  handlers = { onLive: vi.fn(), onDown: vi.fn(), onEvent: vi.fn() };
  disconnect = stompSeatEvents.connect(SHOW, handlers as unknown as SeatEventHandlers);
});

afterEach(() => disconnect());

describe('stompSeatEvents', () => {
  it('connects to /ws on the page’s origin with 10 s heart-beats and capped exponential backoff', () => {
    expect(client()).toMatchObject({
      brokerURL: 'ws://localhost:3000/ws',
      heartbeatIncoming: 10_000,
      heartbeatOutgoing: 10_000,
      reconnectDelay: 1_000,
      reconnectTimeMode: 1,
      maxReconnectDelay: 30_000,
    });
    expect(client().activate).toHaveBeenCalledOnce();
    expect(brokerUrl({ protocol: 'https:', host: 'seatlock.example' })).toBe('wss://seatlock.example/ws');
    expect(seatTopic(SHOW)).toBe(`/topic/shows/${SHOW.toLowerCase()}/seats`);
  });

  it('puts a fresh token on every (re)connect, and connects without one rather than stopping', async () => {
    await client().beforeConnect(client());
    expect(client().connectHeaders).toEqual({ Authorization: 'Bearer token-1' });

    fake.getValidAccessToken.mockResolvedValueOnce('token-2'); // an hour later: refreshed
    await client().beforeConnect(client());
    expect(client().connectHeaders).toEqual({ Authorization: 'Bearer token-2' });

    fake.getValidAccessToken.mockRejectedValueOnce(new Error('offline'));
    await expect(client().beforeConnect(client())).resolves.toBeUndefined();
    expect(client().connectHeaders).toEqual({});
  });

  it('subscribes to the show’s topic on connect, then reports live and passes valid updates on', () => {
    client().connected = true;
    client().onConnect();
    expect(client().subscriptions.map((s) => s.destination)).toEqual([seatTopic(SHOW)]);
    expect(handlers.onLive).toHaveBeenCalledOnce();

    const deliver = client().subscriptions[0]!.callback;
    deliver({ body: JSON.stringify(update) });
    expect(handlers.onEvent).toHaveBeenCalledWith(update);

    deliver({ body: 'not json' });
    deliver({ body: JSON.stringify({ ...update, status: 'STOLEN' }) });
    deliver({ body: JSON.stringify({ ...update, seatIds: 'A1' }) });
    deliver({ body: JSON.stringify({ ...update, showId: 'another-show' }) });
    expect(handlers.onEvent).toHaveBeenCalledOnce();
  });

  it('reports down on a closed socket or an ERROR frame', () => {
    client().onWebSocketClose();
    client().onStompError();
    expect(handlers.onDown).toHaveBeenCalledTimes(2);
  });

  it('reconnects at once when the network comes back or the tab becomes visible, only while down', async () => {
    const c = client();
    // Down, waiting for the backoff timer
    window.dispatchEvent(new Event('online'));
    await vi.waitFor(() => expect(c.activate).toHaveBeenCalledTimes(2));
    expect(c.deactivate).toHaveBeenCalledOnce(); // cancels the scheduled retry first

    setVisibility('visible');
    document.dispatchEvent(new Event('visibilitychange'));
    await vi.waitFor(() => expect(c.activate).toHaveBeenCalledTimes(3));

    setVisibility('hidden');
    document.dispatchEvent(new Event('visibilitychange'));

    // An attempt under way (beforeConnect ran, no open/close yet): don't start another
    await c.beforeConnect(c);
    window.dispatchEvent(new Event('online'));

    // Connected: nothing to do
    c.connected = true;
    c.onConnect();
    window.dispatchEvent(new Event('online'));
    setVisibility('visible');
    document.dispatchEvent(new Event('visibilitychange'));

    await Promise.resolve();
    expect(c.activate).toHaveBeenCalledTimes(3);
  });

  it('disconnect deactivates, removes the listeners and silences late callbacks', () => {
    const c = client();
    disconnect();
    expect(c.deactivate).toHaveBeenCalledOnce();
    c.onWebSocketClose();
    c.onConnect();
    window.dispatchEvent(new Event('online'));
    expect(handlers.onDown).not.toHaveBeenCalled();
    expect(handlers.onLive).not.toHaveBeenCalled();
    expect(c.deactivate).toHaveBeenCalledOnce();
  });
});

describe('parseSeatUpdate', () => {
  it('normalises a missing heldUntil to null and the show id to lower case', () => {
    const rest: Partial<typeof update> = { ...update };
    delete rest.heldUntil;
    expect(parseSeatUpdate(JSON.stringify({ ...rest, showId: SHOW, status: 'RELEASED' }))).toEqual({
      ...update,
      showId: SHOW.toLowerCase(),
      status: 'RELEASED',
      heldUntil: null,
    });
    expect(parseSeatUpdate('null')).toBeNull();
  });
});

function setVisibility(state: DocumentVisibilityState) {
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => state });
}
