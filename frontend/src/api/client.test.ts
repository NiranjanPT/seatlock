import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useAuthStore } from '../auth/authStore';
import { server } from '../test/server';
import { makeAccessToken, tokenResponse } from '../test/tokens';
import { api } from './client';
import { REFRESH_LOCK } from './refresh';

const unauthorized = () =>
  HttpResponse.json(
    { title: 'Unauthorized', status: 401, detail: 'A valid access token is required.' },
    { status: 401 },
  );

/** A promise plus its resolve function: lets a test hold a handler until a condition is met. */
function deferred() {
  let resolve!: () => void;
  const promise = new Promise<void>((r) => (resolve = r));
  return { promise, resolve };
}

describe('request headers', () => {
  it('sends the bearer token, a new correlation id per request and the browser-mode header', async () => {
    const token = makeAccessToken();
    useAuthStore.getState().setSession(token);
    const seen: Headers[] = [];
    server.use(
      http.get('/api/v1/things', ({ request }) => {
        seen.push(request.headers);
        return HttpResponse.json({});
      }),
    );

    await api.get('/things');
    await api.get('/things');

    expect(seen[0]!.get('authorization')).toBe(`Bearer ${token}`);
    expect(seen[0]!.get('x-auth-client')).toBe('web');
    const ids = seen.map((h) => h.get('x-correlation-id'));
    expect(ids[0]).toMatch(/^[A-Za-z0-9._-]{1,100}$/); // what the backend accepts
    expect(ids[0]).not.toBe(ids[1]);
  });

  it('sends no Authorization header when nobody is logged in', async () => {
    let auth: string | null = 'unset';
    server.use(
      http.get('/api/v1/things', ({ request }) => {
        auth = request.headers.get('authorization');
        return HttpResponse.json({});
      }),
    );

    await api.get('/things');

    expect(auth).toBeNull();
  });
});

describe('401 handling', () => {
  it('three parallel 401s cause exactly ONE refresh, then all three are retried with the new token', async () => {
    const stale = makeAccessToken({ expiresIn: -60 });
    const fresh = makeAccessToken();
    useAuthStore.getState().setSession(stale);

    const allThreeRejected = deferred();
    let rejected = 0;
    let refreshCalls = 0;
    const retriedWith: string[] = [];
    server.use(
      http.get('/api/v1/things/:id', ({ request, params }) => {
        const auth = request.headers.get('authorization');
        if (auth === `Bearer ${fresh}`) {
          retriedWith.push(String(params.id));
          return HttpResponse.json({ id: params.id });
        }
        if (++rejected === 3) allThreeRejected.resolve();
        return unauthorized();
      }),
      // The refresh answers only after all three requests got their 401, so all three must share it
      http.post('/api/v1/auth/refresh', async () => {
        refreshCalls++;
        await allThreeRejected.promise;
        return HttpResponse.json(tokenResponse(fresh));
      }),
    );

    const results = await Promise.all([api.get('/things/1'), api.get('/things/2'), api.get('/things/3')]);

    expect(refreshCalls).toBe(1);
    expect(retriedWith.sort()).toEqual(['1', '2', '3']);
    expect(results.map((r) => (r.data as { id: string }).id)).toEqual(['1', '2', '3']);
    expect(useAuthStore.getState().accessToken).toBe(fresh);
  });

  it('retries only once: a second 401 is returned to the caller', async () => {
    useAuthStore.getState().setSession(makeAccessToken());
    let refreshCalls = 0;
    let calls = 0;
    server.use(
      http.get('/api/v1/things', () => {
        calls++;
        return unauthorized();
      }),
      http.post('/api/v1/auth/refresh', () => {
        refreshCalls++;
        return HttpResponse.json(tokenResponse(makeAccessToken()));
      }),
    );

    await expect(api.get('/things')).rejects.toMatchObject({ response: { status: 401 } });
    expect(calls).toBe(2);
    expect(refreshCalls).toBe(1);
  });

  it('never refreshes for the auth endpoints themselves', async () => {
    let refreshCalls = 0;
    server.use(
      http.post('/api/v1/auth/login', () => unauthorized()),
      http.post('/api/v1/auth/refresh', () => {
        refreshCalls++;
        return HttpResponse.json(tokenResponse(makeAccessToken()));
      }),
    );

    await expect(api.post('/auth/login', {})).rejects.toMatchObject({ response: { status: 401 } });
    expect(refreshCalls).toBe(0);
  });

  it('a failed refresh ends the session and returns the original 401', async () => {
    useAuthStore.getState().setSession(makeAccessToken());
    server.use(
      http.get('/api/v1/things', () => unauthorized()),
      http.post('/api/v1/auth/refresh', () => unauthorized()),
    );

    await expect(api.get('/things')).rejects.toMatchObject({ response: { status: 401 } });
    expect(useAuthStore.getState()).toMatchObject({ status: 'anonymous', accessToken: null, user: null });
  });

  it('a refresh that fails for a network reason keeps the session (it says nothing about the session)', async () => {
    useAuthStore.getState().setSession(makeAccessToken());
    server.use(
      http.get('/api/v1/things', () => unauthorized()),
      http.post('/api/v1/auth/refresh', () => HttpResponse.error()),
    );

    await expect(api.get('/things')).rejects.toMatchObject({ response: { status: 401 } });
    expect(useAuthStore.getState().status).toBe('authenticated');
  });
});

describe('Web Locks across tabs', () => {
  const original = Object.getOwnPropertyDescriptor(navigator, 'locks');

  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    if (original) Object.defineProperty(navigator, 'locks', original);
    else delete (navigator as { locks?: unknown }).locks;
  });

  /** A minimal, real mutex with the Web Locks API shape. */
  function installFakeLocks() {
    const names: string[] = [];
    let tail: Promise<unknown> = Promise.resolve();
    const locks = {
      request: <T>(name: string, task: () => Promise<T>): Promise<T> => {
        names.push(name);
        const run = tail.then(task, task);
        tail = run.catch(() => undefined);
        return run;
      },
    };
    Object.defineProperty(navigator, 'locks', { value: locks, configurable: true });
    return names;
  }

  it('two tabs refreshing at the same moment run one after the other, never concurrently', async () => {
    const names = installFakeLocks();
    let concurrent = 0;
    let maxConcurrent = 0;
    let rotations = 0;
    server.use(
      http.post('/api/v1/auth/refresh', async () => {
        maxConcurrent = Math.max(maxConcurrent, ++concurrent);
        await new Promise((r) => setTimeout(r, 20));
        concurrent--;
        rotations++;
        return HttpResponse.json(tokenResponse(makeAccessToken()));
      }),
    );
    // Two independent module instances = two tabs, each with its own memory and single-flight promise
    const tabA = await import('./refresh');
    vi.resetModules();
    const tabB = await import('./refresh');
    expect(tabA.refreshAccessToken).not.toBe(tabB.refreshAccessToken);

    await Promise.all([tabA.refreshAccessToken(), tabB.refreshAccessToken()]);

    expect(names).toEqual([REFRESH_LOCK, REFRESH_LOCK]);
    expect(rotations).toBe(2); // each tab got its own token...
    expect(maxConcurrent).toBe(1); // ...but the second only after the first finished (and its cookie landed)
  });
});
