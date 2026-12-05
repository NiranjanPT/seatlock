import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { useAuthStore } from '../auth/authStore';
import { server } from '../test/server';
import { makeAccessToken, tokenResponse } from '../test/tokens';
import { getValidAccessToken, refreshAccessToken } from './refresh';

function countRefreshes(answerWith: string) {
  const counter = { calls: 0 };
  server.use(
    http.post('/api/v1/auth/refresh', ({ request }) => {
      counter.calls++;
      expect(request.headers.get('x-auth-client')).toBe('web');
      expect(request.headers.get('x-correlation-id')).toBeTruthy();
      return HttpResponse.json(tokenResponse(answerWith));
    }),
  );
  return counter;
}

describe('getValidAccessToken (for the STOMP client in P10)', () => {
  it('returns the token in memory while it is valid for more than 30 s, without a request', async () => {
    const token = makeAccessToken({ expiresIn: 600 });
    useAuthStore.getState().setSession(token);
    const refreshes = countRefreshes(makeAccessToken());

    await expect(getValidAccessToken()).resolves.toBe(token);
    expect(refreshes.calls).toBe(0);
  });

  it('refreshes a token that expires within 30 s', async () => {
    useAuthStore.getState().setSession(makeAccessToken({ expiresIn: 20 }));
    const fresh = makeAccessToken();
    const refreshes = countRefreshes(fresh);

    await expect(getValidAccessToken()).resolves.toBe(fresh);
    expect(refreshes.calls).toBe(1);
  });

  it('refreshes when there is no token (e.g. after a reload), once for concurrent callers', async () => {
    const fresh = makeAccessToken();
    const refreshes = countRefreshes(fresh);

    const tokens = await Promise.all([getValidAccessToken(), getValidAccessToken(), refreshAccessToken()]);

    expect(tokens).toEqual([fresh, fresh, fresh]);
    expect(refreshes.calls).toBe(1);
  });
});

describe('refreshAccessToken', () => {
  it('stores the new session', async () => {
    const fresh = makeAccessToken({ name: 'Ravi Kumar', role: 'ADMIN' });
    countRefreshes(fresh);

    await refreshAccessToken();

    expect(useAuthStore.getState()).toMatchObject({
      status: 'authenticated',
      accessToken: fresh,
      user: { name: 'Ravi Kumar', role: 'ADMIN' },
    });
  });

  it('starts a new refresh once the previous one has settled', async () => {
    const refreshes = countRefreshes(makeAccessToken());

    await refreshAccessToken();
    await refreshAccessToken();

    expect(refreshes.calls).toBe(2);
  });
});
