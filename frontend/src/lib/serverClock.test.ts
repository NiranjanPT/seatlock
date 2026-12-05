import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { api } from '../api/client';
import { server } from '../test/server';
import { recordServerDate, resetServerClock, serverNow, serverOffsetMs } from './serverClock';

afterEach(() => resetServerClock());

describe('serverClock', () => {
  it('is the client clock until a Date header has been seen', () => {
    expect(serverOffsetMs()).toBe(0);
    recordServerDate(undefined, 0, 10);
    recordServerDate('not a date', 0, 10);
    expect(serverOffsetMs()).toBe(0);
  });

  it('takes the midpoint of the round trip and centres the whole-second Date', () => {
    // Sent at client 1000, received at client 1200; the server stamped 10:00:00 (any time in 10:00:00.000–.999)
    const date = 'Sat, 05 Dec 2026 10:00:00 GMT';
    recordServerDate(date, 1000, 1200);
    expect(serverOffsetMs()).toBe(Date.parse(date) + 500 - 1100);
  });

  it('trusts the sample with the shortest round trip', () => {
    const date = 'Sat, 05 Dec 2026 10:00:00 GMT';
    recordServerDate(date, 0, 4000); // slow: ±2 s of doubt
    recordServerDate(date, 10_000, 10_040); // fast
    recordServerDate(date, 20_000, 23_000);
    expect(serverOffsetMs()).toBe(Date.parse(date) + 500 - 10_020);
  });

  it('serverNow is the client clock plus the offset', () => {
    const ahead = new Date(Date.now() + 180_000).toUTCString(); // the server is 3 minutes ahead
    const t = Date.now();
    recordServerDate(ahead, t, t);
    expect(serverNow() - Date.now()).toBeGreaterThan(179_000);
    expect(serverNow() - Date.now()).toBeLessThan(181_000);
  });

  it('every API response feeds it, errors included', async () => {
    const ahead = new Date(Date.now() + 120_000).toUTCString();
    server.use(
      http.get('/api/v1/clock-probe', () => HttpResponse.json({}, { status: 503, headers: { Date: ahead } })),
    );
    await expect(api.get('/clock-probe')).rejects.toThrow();
    expect(serverOffsetMs()).toBeGreaterThan(118_000);
    expect(serverOffsetMs()).toBeLessThan(122_000);
  });
});
